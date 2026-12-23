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
import com.infinitycode.BuildConfig
import com.infinitycode.announcements.AnnouncementRefreshSignal
import com.infinitycode.announcements.AnnouncementRepository
import com.infinitycode.announcements.AnnouncementUiState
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
import com.infinitycode.data.db.ProviderType
import com.infinitycode.engine.DirectChatClient
import com.infinitycode.engine.DirectChatEndpoint
import com.infinitycode.engine.DirectChatEvent
import com.infinitycode.engine.DirectChatImage
import com.infinitycode.engine.DirectChatMessage
import com.infinitycode.engine.OpenCodeAttachment
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeSessionLookup
import com.infinitycode.engine.OpenCodeSessionResult
import com.infinitycode.engine.OpenCodeStreamEvent
import com.infinitycode.engine.ProotRunner
import com.infinitycode.floatingchat.FloatingChatBridge
import com.infinitycode.floatingchat.FloatingChatCommandHandler
import com.infinitycode.floatingchat.FloatingChatSnapshot
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProjectModelOverrideEntity
import com.infinitycode.included.INCLUDED_PROVIDER_ID
import com.infinitycode.included.IncludedModelErrors
import com.infinitycode.included.IncludedModels
import com.infinitycode.included.IncludedModelsManager
import com.infinitycode.included.IncludedModelsState
import com.infinitycode.included.OpenCodeFreeModels
import com.infinitycode.included.OpenCodeFreeModelsAvailability
import com.infinitycode.included.OpenCodeFreeModelsManager
import com.infinitycode.included.OpenCodeFreeModelsState
import com.infinitycode.model.ChatStatusLabels
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.DeviceArch
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.ExitSafetyRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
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
import kotlinx.coroutines.flow.timeout
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

    /**
     * If OpenCode accepts the prompt but never emits even one stream event (server.connected or
     * a model/tool event), fail with an actionable connection error instead of spinning forever.
     */
    fun initialConnectTimedOut(
        quietMs: Long,
        receivedAnyEvent: Boolean,
        limitMs: Long = INITIAL_CONNECT_TIMEOUT_MS,
    ): Boolean = !receivedAnyEvent && limitMs > 0L && quietMs >= limitMs

    const val INITIAL_CONNECT_TIMEOUT_MS = 30_000L
}

/**
 * Makes sure every chat turn has a stable identity (active chat id or draft token) before it
 * starts. Without one, launchTurn() cannot register/cancel/finalize the turn and a fresh app
 * launch used to strand "Connecting to OpenCode…" forever.
 */
internal fun ensureChatTurnIdentity(
    state: ChatScreenUiState,
    newDraftToken: () -> String = { java.util.UUID.randomUUID().toString() },
): ChatScreenUiState {
    if (state.activeChatId != null || state.pendingDraftToken != null) return state
    return state.copy(pendingDraftToken = newDraftToken())
}

private data class CatalogCombineState(
    val roomModels: List<CachedCatalogModelEntity>,
    val overrides: List<ProjectModelOverrideEntity>,
    val included: IncludedModelsState,
    val freeAllowlist: OpenCodeFreeModelsState,
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val chatRepo = ChatRepository(db.chatDao())
    private val providerRepo = ProviderRepository(db.providerDao())
    private val prefsRepo = InstallPreferencesRepository(application)
    private val openCodeClient = OpenCodeClient()
    private val directChatClient = DirectChatClient()
    private val modelCatalogRepo = ModelCatalogRepository(db.modelCatalogDao(), openCodeClient)
    private val prootRunner = ProotRunner(application)
    private val announcementRepo = AnnouncementRepository(
        announcementDao = db.announcementDao(),
        prefsRepo = prefsRepo,
    )

    val announcementUiState: StateFlow<AnnouncementUiState> = announcementRepo.uiState

    private val _activeChatId = MutableStateFlow<String?>(null)
    // Give the very first screen a draft identity up front. Without it, a prompt sent
    // before any New chat/restore action used to hit a null turn key in launchTurn() and
    // sit on "Connecting to OpenCode…" forever without starting a turn.
    private val _chatUiState = MutableStateFlow(
        ChatScreenUiState(pendingDraftToken = java.util.UUID.randomUUID().toString()),
    )
    val chatUiState: StateFlow<ChatScreenUiState> = _chatUiState.asStateFlow()

    /** 32-bit ARM phones cannot run OpenCode's ARM64-only local agent; use direct HTTP chat instead. */
    private fun isDirectChatMode(): Boolean =
        !DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported

    private fun updateChatTurnUi(chatId: String, transform: (ChatScreenUiState) -> ChatScreenUiState) {
        _chatUiState.update { state ->
            val current = state.turnUiByChat[chatId] ?: ChatTurnUiState()
            val transformed = transform(
                state.copy(
                    isStreaming = current.isStreaming,
                    streamingText = current.streamingText,
                    streamingReasoning = current.streamingReasoning,
                    reasoningStartedAtMs = current.reasoningStartedAtMs,
                    streamingStatus = current.streamingStatus,
                    errorMessage = current.errorMessage,
                    canRetryLastPrompt = current.canRetryLastPrompt,
                    isSessionMissingOnServer = current.isSessionMissingOnServer,
                    missingSessionMessage = current.missingSessionMessage,
                    pendingPermission = current.pendingPermission,
                    activeToolCards = current.activeToolCards,
                    pendingForm = current.pendingForm,
                ),
            )
            val updated = ChatTurnUiState(
                isStreaming = transformed.isStreaming,
                streamingText = transformed.streamingText,
                streamingReasoning = transformed.streamingReasoning,
                reasoningStartedAtMs = transformed.reasoningStartedAtMs,
                streamingStatus = transformed.streamingStatus,
                errorMessage = transformed.errorMessage,
                canRetryLastPrompt = transformed.canRetryLastPrompt,
                isSessionMissingOnServer = transformed.isSessionMissingOnServer,
                missingSessionMessage = transformed.missingSessionMessage,
                pendingPermission = transformed.pendingPermission,
                activeToolCards = transformed.activeToolCards,
                pendingForm = transformed.pendingForm,
            )
            val turnStates = if (updated == ChatTurnUiState()) {
                state.turnUiByChat - chatId
            } else {
                state.turnUiByChat + (chatId to updated)
            }
            val runningChats = if (updated.isStreaming) {
                state.runningChatIds + chatId
            } else {
                state.runningChatIds - chatId
            }
            val activeTurnId = when {
                state.activeChatId != chatId -> state.activeTurnChatId
                updated.isStreaming -> chatId
                state.activeTurnChatId == chatId -> null
                else -> state.activeTurnChatId
            }
            val visible = if (state.activeChatId == chatId) transformed else state
            visible.copy(
                activeTurnChatId = activeTurnId,
                runningChatIds = runningChats,
                turnUiByChat = turnStates,
            )
        }
    }

    private fun updateUiForChatSnapshot(
        chatSnapshot: ChatScreenUiState,
        transform: (ChatScreenUiState) -> ChatScreenUiState,
    ) {
        val snapshotDraft = chatSnapshot.pendingDraftToken
        val current = _chatUiState.value
        val mappedChatId = snapshotDraft?.let { draftChatIds[it] }
        val chatId = chatSnapshot.activeChatId ?: mappedChatId?.takeIf { mapped ->
            current.activeChatId == mapped || current.pendingDraftToken != snapshotDraft
        }
        if (chatId != null) {
            updateChatTurnUi(chatId, transform)
        } else {
            _chatUiState.update { state ->
                if (state.pendingDraftToken == snapshotDraft) transform(state) else state
            }
        }
    }

    private fun chatTurnKey(chatSnapshot: ChatScreenUiState): String? =
        chatSnapshot.activeChatId ?: chatSnapshot.pendingDraftToken?.let { "draft:$it" }

    /**
     * Once a draft turn has a real Room session, route future setup updates for the original
     * snapshot to that chat and keep the active turn registered under its real chat id.
     */
    private fun bindDraftTurnToChat(draftToken: String?, localChatId: String, currentTurnJob: Job?) {
        if (draftToken == null) return
        draftChatIds[draftToken] = localChatId
        if (currentTurnJob != null) {
            val draftKey = "draft:$draftToken"
            activeStreamJobs.compute(draftKey) { _, existing ->
                if (existing === currentTurnJob) null else existing
            }
            activeStreamJobs[localChatId] = currentTurnJob
        }
    }

    private fun resolveActiveTurnOwner(
        chatSnapshot: ChatScreenUiState,
        turnKey: String,
    ): Job? {
        val boundChatId = chatSnapshot.activeChatId
            ?: chatSnapshot.pendingDraftToken?.let { draftChatIds[it] }
        return activeStreamJobs[turnKey] ?: boundChatId?.let { activeStreamJobs[it] }
    }

    private fun failTurnSetup(
        chatSnapshot: ChatScreenUiState,
        turnKey: String?,
        prompt: String? = null,
        attachments: List<ComposerAttachment> = emptyList(),
        message: String,
        canRetry: Boolean = prompt != null,
    ) {
        if (prompt != null && turnKey != null) {
            lastFailedPromptByChat[turnKey] = prompt
            lastFailedAttachmentsByChat[turnKey] = attachments
        }
        updateUiForChatSnapshot(chatSnapshot) { state ->
            state.copy(
                isStreaming = false,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = "",
                pendingPermission = null,
                pendingForm = null,
                activeToolCards = emptyList(),
                errorMessage = message,
                canRetryLastPrompt = canRetry,
            )
        }
        drainQueuedPrompt()
    }

    /**
     * Starts a turn and registers its job *before* it runs, so Stop/Exit can cancel a turn
     * while the OpenCode session is still being created (before the SSE stream exists).
     */
    private fun launchTurn(
        chatSnapshot: ChatScreenUiState,
        block: suspend () -> Unit,
    ) {
        val turnKey = chatTurnKey(chatSnapshot)
        if (turnKey == null) {
            failTurnSetup(
                chatSnapshot = chatSnapshot,
                turnKey = null,
                message = "Could not start this chat turn because the chat state was reset. Please try sending again.",
                canRetry = false,
            )
            return
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val thisJob = currentCoroutineContext()[Job]
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Cancelled before executeRealOpenCodeTurn handed the key to its stream job.
                // Never clear a newer turn that already replaced this job for the same chat.
                val currentOwner = resolveActiveTurnOwner(chatSnapshot, turnKey)
                if (currentOwner == null || currentOwner === thisJob) {
                    updateUiForChatSnapshot(chatSnapshot) { state ->
                        state.copy(
                            isStreaming = false,
                            streamingText = "",
                            streamingReasoning = "",
                            reasoningStartedAtMs = null,
                            streamingStatus = "",
                            pendingPermission = null,
                            pendingForm = null,
                            activeToolCards = emptyList(),
                        )
                    }
                }
                throw e
            } catch (t: Throwable) {
                // Never leave the UI stranded on "Connecting to OpenCode…" if setup throws
                // before the turn's own collector/error handling takes over.
                val currentOwner = resolveActiveTurnOwner(chatSnapshot, turnKey)
                if (currentOwner == null || currentOwner === thisJob) {
                    EnvironmentCoordinator.appendLog(
                        "CHAT",
                        "Turn setup failed: ${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                        isError = true,
                    )
                    val message = IncludedModelErrors.humanize(t.message)
                        ?: "Could not start the chat turn. Please try again."
                    val boundChatId = chatSnapshot.activeChatId
                        ?: chatSnapshot.pendingDraftToken?.let { draftChatIds[it] }
                    val hasRetry = lastFailedPromptByChat.containsKey(turnKey) ||
                        (boundChatId != null && lastFailedPromptByChat.containsKey(boundChatId))
                    failTurnSetup(
                        chatSnapshot = chatSnapshot,
                        turnKey = turnKey,
                        message = message,
                        canRetry = hasRetry,
                    )
                }
            }
        }
        activeStreamJobs.remove(turnKey)?.takeIf { it !== job }?.cancel()
        activeStreamJobs[turnKey] = job
        job.invokeOnCompletion {
            if (activeStreamJobs[turnKey] === job) activeStreamJobs.remove(turnKey)
            chatSnapshot.pendingDraftToken?.let { draftChatIds.remove(it) }
        }
        job.start()
    }

    private fun updateUiForTurn(chatId: String?, transform: (ChatScreenUiState) -> ChatScreenUiState) {
        if (chatId != null) updateChatTurnUi(chatId, transform)
        else _chatUiState.update(transform)
    }

    private fun ChatScreenUiState.rootTurnUi(): ChatTurnUiState = ChatTurnUiState(
        isStreaming = isStreaming,
        streamingText = streamingText,
        streamingReasoning = streamingReasoning,
        reasoningStartedAtMs = reasoningStartedAtMs,
        streamingStatus = streamingStatus,
        errorMessage = errorMessage,
        canRetryLastPrompt = canRetryLastPrompt,
        isSessionMissingOnServer = isSessionMissingOnServer,
        missingSessionMessage = missingSessionMessage,
        pendingPermission = pendingPermission,
        activeToolCards = activeToolCards,
        pendingForm = pendingForm,
    )

    private fun ChatScreenUiState.projectTurn(chatId: String): ChatScreenUiState {
        val turn = turnUiByChat[chatId] ?: ChatTurnUiState()
        return copy(
            activeChatId = chatId,
            pendingDraftToken = null,
            isStreaming = turn.isStreaming,
            streamingText = turn.streamingText,
            streamingReasoning = turn.streamingReasoning,
            reasoningStartedAtMs = turn.reasoningStartedAtMs,
            streamingStatus = turn.streamingStatus,
            errorMessage = turn.errorMessage,
            canRetryLastPrompt = turn.canRetryLastPrompt,
            isSessionMissingOnServer = turn.isSessionMissingOnServer,
            missingSessionMessage = turn.missingSessionMessage,
            pendingPermission = turn.pendingPermission,
            activeToolCards = turn.activeToolCards,
            pendingForm = turn.pendingForm,
            activeTurnChatId = chatId.takeIf { turn.isStreaming },
        )
    }

    private val _providerUiState = MutableStateFlow(ProviderUiState())
    val providerUiState: StateFlow<ProviderUiState> = _providerUiState.asStateFlow()

    private val _modelCatalogUiState = MutableStateFlow(ModelCatalogUiState())
    val modelCatalogUiState: StateFlow<ModelCatalogUiState> = _modelCatalogUiState.asStateFlow()

    private val _historyFilter = MutableStateFlow(ChatHistoryFilter.ALL)
    private val _searchQuery = MutableStateFlow("")
    private val _selectedProjectFilter = MutableStateFlow<String?>(null)
    private val _historyError = MutableStateFlow<String?>(null)
    private val _historyReloadNonce = MutableStateFlow(0)

    private val activeStreamJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val draftChatIds = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val providerConfigMutex = Mutex()
    private val lastFailedPromptByChat = mutableMapOf<String, String>()
    private val lastFailedAttachmentsByChat = mutableMapOf<String, List<ComposerAttachment>>()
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
            val page = try {
                chatRepo.getOlderMessages(chatId, oldest.createdAtMs, MESSAGE_WINDOW)
            } catch (e: kotlinx.coroutines.CancellationException) {
                loadingOlder = false
                throw e
            } catch (e: Exception) {
                loadingOlder = false
                return@launch
            }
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

        // Observe cached/live OpenCode catalog models, per-project overrides, admin-provided
        // paid models and the OpenCode free-model allowlist.
        viewModelScope.launch {
            combine(
                modelCatalogRepo.catalogModelsFlow,
                modelCatalogRepo.projectOverridesFlow,
                IncludedModelsManager.state,
                OpenCodeFreeModelsManager.state,
            ) { models, overrides, included, freeAllowlist ->
                CatalogCombineState(models, overrides, included, freeAllowlist)
            }.collect { combinedFlow ->
                val roomModels = combinedFlow.roomModels
                val included = combinedFlow.included
                val freeAllowlist = combinedFlow.freeAllowlist
                val curatedModels = OpenCodeFreeModels.applyAllowlist(roomModels, freeAllowlist.entries)
                val mergedModels = IncludedModels.mergeCatalog(curatedModels, included.models)
                val rawOpenCodeFreeCount = roomModels.count {
                    ModelCatalogRepository.isOpenCodeFreeModel(it)
                }
                val allowedMatchCount = OpenCodeFreeModels.allowedMatchCount(
                    roomModels,
                    freeAllowlist.entries,
                )
                val enabledAllowlistCount = OpenCodeFreeModels.enabledCount(freeAllowlist.entries)
                val showNoFreeModelsNotice = allowedMatchCount == 0 &&
                    (rawOpenCodeFreeCount > 0 || enabledAllowlistCount == 0)
                val allowedOpenCodeIds = mergedModels
                    .filter { it.providerId.equals("opencode", ignoreCase = true) }
                    .map { it.modelId }
                    .toSet()

                _modelCatalogUiState.update { state ->
                    state.copy(
                        models = mergedModels,
                        projectOverrides = combinedFlow.overrides,
                        includedModels = included.models,
                        includedAvailability = included.availability,
                        includedError = included.errorMessage,
                        openCodeFreeAllowlist = freeAllowlist.entries,
                        openCodeFreeAllowlistAvailability = freeAllowlist.availability,
                        openCodeFreeAllowlistError = freeAllowlist.errorMessage,
                        openCodeFreeCatalogCount = rawOpenCodeFreeCount,
                        openCodeFreeAllowedMatchCount = allowedMatchCount,
                        openCodeFreeAllowlistEnabledCount = enabledAllowlistCount,
                        showNoOpenCodeFreeModelsNotice = showNoFreeModelsNotice,
                        isShowingCached = mergedModels.isNotEmpty() && state.lastRefreshedAtMs == 0L,
                        emptyReason = if (mergedModels.isEmpty()) {
                            val h = EnvironmentCoordinator.runtimeHealthFlow.value
                            ModelCatalogRepository.emptyCatalogReason(
                                isOnline = _chatUiState.value.isOnline,
                                lifecyclePhase = h.lifecyclePhase,
                                isServerAlive = h.isServerAlive,
                                lastCatalogError = state.catalogError,
                                isRefreshing = state.isRefreshing,
                                directChatMode = !DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported,
                            )
                        } else null,
                    )
                }
                // If the currently selected OpenCode model was hidden/disabled by the admin,
                // clear the selection so a turned-off free model can never be used silently.
                _chatUiState.update { state ->
                    val provider = state.selectedCatalogProviderId
                    val modelId = state.selectedCatalogModelId
                    if (
                        provider != null &&
                        provider.equals("opencode", ignoreCase = true) &&
                        !modelId.isNullOrBlank() &&
                        modelId !in allowedOpenCodeIds
                    ) {
                        state.copy(selectedCatalogProviderId = null, selectedCatalogModelId = null)
                    } else {
                        state
                    }
                }
                recomputeActiveModelBadge()
            }
        }

        // Explicit admin "Set as default" choice: apply it as the global default when set,
        // without ever changing default just because a model was enabled.
        viewModelScope.launch {
            IncludedModelsManager.state
                .map { state -> state.models.firstOrNull { it.enabled && it.isDefault }?.id }
                .distinctUntilChanged()
                .collect { adminDefaultId ->
                    if (adminDefaultId.isNullOrBlank()) return@collect
                    val prefs = prefsRepo.getSnapshot()
                    if (prefs.defaultCatalogModelId != adminDefaultId ||
                        !prefs.defaultCatalogProviderId.equals(INCLUDED_PROVIDER_ID, ignoreCase = true)
                    ) {
                        prefsRepo.setDefaultCatalogModel(INCLUDED_PROVIDER_ID, adminDefaultId)
                        _modelCatalogUiState.update {
                            it.copy(
                                defaultCatalogProviderId = INCLUDED_PROVIDER_ID,
                                defaultCatalogModelId = adminDefaultId,
                            )
                        }
                        _chatUiState.update {
                            it.copy(
                                selectedCatalogProviderId = INCLUDED_PROVIDER_ID,
                                selectedCatalogModelId = adminDefaultId,
                            )
                        }
                        recomputeActiveModelBadge()
                    }
                }
        }

        // Sync the hidden included-models provider into OpenCode whenever the enabled list changes.
        viewModelScope.launch {
            IncludedModelsManager.state
                .map { state ->
                    state.enabledModels.joinToString("|") { "${it.id}:${it.displayName}:${it.enabled}" }
                }
                .distinctUntilChanged()
                .collect {
                    viewModelScope.launch(Dispatchers.IO) {
                        providerConfigMutex.withLock {
                            providerSyncDelegate.syncIncludedProviderToOpenCode()
                        }
                    }
                }
        }

        // Refresh the hidden provider's OpenCode credential whenever the Supabase token rotates.
        viewModelScope.launch {
            IncludedModelsManager.session
                .map { it?.accessToken }
                .distinctUntilChanged()
                .collect { token ->
                    if (!token.isNullOrBlank()) {
                        viewModelScope.launch(Dispatchers.IO) {
                            providerConfigMutex.withLock {
                                providerSyncDelegate.syncIncludedProviderToOpenCode()
                            }
                        }
                    }
                }
        }
        IncludedModelsManager.requestRefresh()
        OpenCodeFreeModelsManager.requestRefresh()

        // Auto-sync any pending providers (with backoff) and refresh OpenCode models whenever OpenCode becomes healthy!
        viewModelScope.launch {
            EnvironmentCoordinator.runtimeHealthFlow.collect { health ->
                val becameAlive = health.isServerAlive && !wasServerAliveForCatalog
                wasServerAliveForCatalog = health.isServerAlive
                if (becameAlive) {
                    launch {
                        providerSyncDelegate.syncPendingProvidersWithBackoff()
                        providerConfigMutex.withLock {
                            providerSyncDelegate.syncIncludedProviderToOpenCode()
                        }
                        refreshModelCatalog()
                        refreshSlashCommands()
                        probeWebSearchAvailability()
                    }
                    // Server just recovered: dispatch anything queued while it was down.
                    drainQueuedPrompt()
                } else if (_modelCatalogUiState.value.models.isEmpty()) {
                    _modelCatalogUiState.update { st ->
                        val nextReason = ModelCatalogRepository.emptyCatalogReason(
                            isOnline = _chatUiState.value.isOnline,
                            lifecyclePhase = health.lifecyclePhase,
                            isServerAlive = health.isServerAlive,
                            lastCatalogError = st.catalogError,
                            isRefreshing = st.isRefreshing,
                            directChatMode = !DeviceArch.fromSupportedAbis(Build.SUPPORTED_ABIS.toList()).isOpenCodeSupported,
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
                    activeModelLabel = chatState.activeModelName
                        ?: chatState.activeModelDisplayLabel.orEmpty(),
                    errorMessage = chatState.errorMessage,
                    isServerAlive = health.isServerAlive,
                )
            }.distinctUntilChanged().collect { snapshot ->
                FloatingChatBridge.publishSnapshot(snapshot)
                // Each running chat turn counts as one live session in the service notification.
                val runningChats = _chatUiState.value.runningChatIds.size
                val activeStreams = if (runningChats == 0 && snapshot.isStreaming) 1 else runningChats
                EnvironmentCoordinator.updateChatSessionCount(activeStreams)
                ExitSafetyRegistry.setActiveChatStreams(activeStreams)
            }
        }
        // "Exit" from the notification: stop any in-flight agent work.
        viewModelScope.launch {
            EnvironmentCoordinator.exitRequests.collect { stopAllStreams() }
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
                        IncludedModelsManager.requestRefresh()
                        OpenCodeFreeModelsManager.requestRefresh()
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
        EnvironmentCoordinator.updateChatSessionCount(0)
        ExitSafetyRegistry.setActiveChatStreams(0)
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
    private fun currentSessionRules(
        state: ChatScreenUiState = _chatUiState.value,
    ): List<com.infinitycode.engine.OpenCodePermissionRule>? =
        OpenCodeSessionRules.rulesFor(state.permissionPolicy, state.agentMode)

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
        if (isDirectChatMode()) {
            _chatUiState.update {
                it.copy(errorMessage = "Server slash commands require the OpenCode local agent (64-bit ARM only).")
            }
            return
        }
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
        _chatUiState.update {
            it.copy(errorMessage = IncludedModelErrors.humanize(message), canRetryLastPrompt = false)
        }
    }

    /**
     * Starts a fresh chat view. If OpenCode is currently healthy, also eagerly prepares a real
     * OpenCode session when requested; otherwise clears to the Home empty composer and binds a
     * real OpenCode session on first message send.
     */
    fun startNewChat(eagerCreateRemoteSession: Boolean = false) {
        // A turn running in the previous chat keeps going in the background.
        val draftToken = java.util.UUID.randomUUID().toString()
        val draftProjectName = _chatUiState.value.pendingProjectName
        val draftProjectPath = activeProjectDirectory
        _activeChatId.value = null
        _chatUiState.update { state ->
            state.copy(
                activeChatId = null,
                pendingDraftToken = draftToken,
                activeSession = null,
                isCreatingSession = eagerCreateRemoteSession,
                messages = emptyList(),
                composerText = "",
                attachments = emptyList(),
                // Running turns live in turnUiByChat and continue independently while this
                // fresh chat gets its own composer and streaming projection.
                isStreaming = false,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = "",
                pendingPermission = null,
                activeToolCards = emptyList(),
                pendingForm = null,
                activeTurnChatId = null,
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
                if (!isDirectChatMode() && health.isServerAlive) {
                    val provider = resolveSelectedProvider()
                    val password = prefsRepo.ensureServerPassword()
                    if (provider != null) {
                        providerSyncDelegate.syncProviderToOpenCode(provider, password)
                    }
                    val created = openCodeClient.createSession(
                        title = "New chat",
                        openCodeProviderId = provider?.openCodeProviderId,
                        modelId = provider?.modelId,
                        directory = draftProjectPath,
                        permissions = currentSessionRules(),
                        port = health.port,
                        password = password,
                    )
                    if (created.success && created.sessionId != null) {
                        val local = chatRepo.createSession(
                            openCodeSessionId = created.sessionId,
                            title = "New chat",
                            projectName = draftProjectName,
                            projectPath = draftProjectPath,
                            providerId = provider?.id,
                            modelId = provider?.modelId,
                        )
                        _chatUiState.update { state ->
                            state.copy(
                                queuedPrompts = state.queuedPrompts.bindDraftPromptsToChat(
                                    draftToken = draftToken,
                                    chatLocalId = local.localId,
                                ),
                            )
                        }
                        val stillActiveDraft = _chatUiState.value.pendingDraftToken == draftToken
                        if (stillActiveDraft) {
                            _activeChatId.value = local.localId
                            _chatUiState.update { state ->
                                if (state.pendingDraftToken == draftToken) {
                                    state.copy(
                                        activeChatId = local.localId,
                                        pendingDraftToken = null,
                                        activeSession = local,
                                        isCreatingSession = false,
                                    ).projectTurn(local.localId)
                                } else state
                            }
                            prefsRepo.setActiveChatLocalId(local.localId)
                        }
                    }
                }
                if (eagerCreateRemoteSession) {
                    _chatUiState.update { state ->
                        if (state.pendingDraftToken == draftToken) state.copy(isCreatingSession = false) else state
                    }
                    drainQueuedPrompt()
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
        _chatUiState.update { state ->
            state.copy(
                activeSession = null,
                isCreatingSession = true,
                errorMessage = null,
                canRetryLastPrompt = false,
                isSessionMissingOnServer = false,
                missingSessionMessage = null,
            ).projectTurn(localId)
        }
        viewModelScope.launch {
            prefsRepo.setActiveChatLocalId(localId)
            val session = chatRepo.getSession(localId) ?: run {
                _chatUiState.update { state ->
                    if (state.activeChatId == localId) state.copy(isCreatingSession = false) else state
                }
                return@launch
            }
            _chatUiState.update { state ->
                if (state.activeChatId == localId) {
                    applySessionModelSelection(state, session).copy(isCreatingSession = false)
                } else state
            }
            recomputeActiveModelBadge()
            // 32-bit direct chat keeps every message locally and has no OpenCode remote session,
            // so there is nothing to verify or mark as missing on the server.
            if (isDirectChatMode()) {
                updateChatTurnUi(localId) {
                    it.copy(isSessionMissingOnServer = false, missingSessionMessage = null)
                }
                if (_activeChatId.value == localId && !_chatUiState.value.isStreaming) drainQueuedPrompt()
                return@launch
            }
            val remoteId = session.openCodeSessionId
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (remoteId.isNullOrBlank()) {
                _chatUiState.update { state ->
                    if (state.activeChatId == localId) state.copy(isCreatingSession = false) else state
                }
                updateChatTurnUi(localId) {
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
                    updateChatTurnUi(localId) {
                        it.copy(isSessionMissingOnServer = false, missingSessionMessage = null)
                    }
                    reconcileChatFromServer(session)
                    if (_activeChatId.value == localId && !_chatUiState.value.isStreaming) drainQueuedPrompt()
                }
                is OpenCodeSessionLookup.Missing -> {
                    updateChatTurnUi(localId) {
                        it.copy(
                            isSessionMissingOnServer = true,
                            missingSessionMessage = "This chat's OpenCode session is no longer on the local server. Your previous messages are preserved here — continue in a new session to send new messages.",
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
        val chatSnapshot = _chatUiState.value
        val currentSession = chatSnapshot.activeSession ?: return
        viewModelScope.launch {
            if (isDirectChatMode()) {
                updateChatTurnUi(currentSession.localId) {
                    it.copy(
                        isSessionMissingOnServer = false,
                        missingSessionMessage = null,
                        isCreatingSession = false,
                    )
                }
                if (_activeChatId.value == currentSession.localId && !_chatUiState.value.isStreaming) {
                    drainQueuedPrompt()
                }
                return@launch
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!health.isServerAlive) {
                _chatUiState.update { state ->
                    if (state.activeChatId == currentSession.localId) {
                        state.copy(errorMessage = "OpenCode server is stopped. Start it before creating a new session.")
                    } else state
                }
                return@launch
            }
            _chatUiState.update { state ->
                if (state.activeChatId == currentSession.localId) state.copy(isCreatingSession = true, errorMessage = null) else state
            }
            val provider = resolveSelectedProvider(chatSnapshot)
            val password = prefsRepo.ensureServerPassword()
            if (provider != null) {
                providerSyncDelegate.syncProviderToOpenCode(provider, password)
            }
            val created = openCodeClient.createSession(
                title = currentSession.title,
                openCodeProviderId = provider?.openCodeProviderId,
                modelId = provider?.modelId,
                directory = currentSession.projectPath ?: activeProjectDirectory,
                permissions = currentSessionRules(chatSnapshot),
                port = health.port,
                password = password,
            )
            if (created.success && created.sessionId != null) {
                chatRepo.updateOpenCodeSessionId(currentSession.localId, created.sessionId)
                _chatUiState.update { state ->
                    if (state.activeChatId == currentSession.localId) {
                        state.copy(
                            isCreatingSession = false,
                            activeSession = currentSession.copy(openCodeSessionId = created.sessionId),
                            isSessionMissingOnServer = false,
                            missingSessionMessage = null,
                        )
                    } else state
                }
                if (_activeChatId.value == currentSession.localId) drainQueuedPrompt()
            } else {
                _chatUiState.update { state ->
                    if (state.activeChatId == currentSession.localId) {
                        state.copy(
                            isCreatingSession = false,
                            errorMessage = created.error ?: "Failed to create a new OpenCode session.",
                        )
                    } else state
                }
            }
        }
    }

    fun sendMessage() {
        val prompt = _chatUiState.value.composerText.trim()
        val pendingAttachments = _chatUiState.value.attachments
        if (prompt.isEmpty() && pendingAttachments.isEmpty()) return
        if (_chatUiState.value.isStreaming || _chatUiState.value.isCreatingSession) {
            enqueuePrompt(prompt, pendingAttachments)
            _chatUiState.update { it.copy(composerText = "", attachments = emptyList(), errorMessage = null) }
            return
        }
        dispatchPrompt(prompt, pendingAttachments, persistUserMessage = true, clearComposer = true)
    }

    fun sendMessageFromFloatingBubble(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        if (_chatUiState.value.isStreaming || _chatUiState.value.isCreatingSession) {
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
                queuedPrompts = it.queuedPrompts + QueuedPrompt(
                    text = text,
                    attachments = attachments,
                    chatLocalId = _activeChatId.value,
                    pendingDraftToken = it.pendingDraftToken,
                ),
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
        val activeChatId = _activeChatId.value
        val activeUiState = _chatUiState.value
        val nextIndex = activeUiState.queuedPrompts.indexOfFirst { queued ->
            queued.belongsToActiveChat(activeChatId, activeUiState.pendingDraftToken)
        }
        if (nextIndex < 0) return
        val next = activeUiState.queuedPrompts[nextIndex]
        // Keep prompts attached to their own chat, and let an idle chat drain its queue even
        // when a different chat still has a background turn running.
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        val activeChatStreaming = activeUiState.isCreatingSession ||
            (activeChatId == null && activeUiState.isStreaming) ||
            (activeChatId != null && activeChatId in activeUiState.runningChatIds)
        if (!shouldDrainQueuedPrompt(
                queuedChatLocalId = next.chatLocalId,
                activeChatId = activeChatId,
                isStreaming = activeChatStreaming,
                isServerAlive = health.isServerAlive || isDirectChatMode(),
                queuedDraftToken = next.pendingDraftToken,
                activeDraftToken = activeUiState.pendingDraftToken,
            )
        ) {
            return
        }
        _chatUiState.update { state ->
            state.copy(queuedPrompts = state.queuedPrompts.filterIndexed { index, _ -> index != nextIndex })
        }
        dispatchPrompt(next.text, next.attachments, persistUserMessage = true, clearComposer = false)
    }

    private fun dispatchPrompt(
        prompt: String,
        attachments: List<ComposerAttachment>,
        persistUserMessage: Boolean,
        clearComposer: Boolean,
    ) {
        var chatSnapshot = ensureChatTurnIdentity(_chatUiState.value)
        // Self-heal any legacy/restored state that has neither an active chat nor a draft
        // token: a turn always needs one so its job and UI state can be keyed correctly.
        if (_chatUiState.value.activeChatId == null && _chatUiState.value.pendingDraftToken == null) {
            val healed = chatSnapshot
            _chatUiState.update { state ->
                if (state.activeChatId == null && state.pendingDraftToken == null) healed else state
            }
            chatSnapshot = _chatUiState.value
        }
        val projectDirectoryAtDispatch = chatSnapshot.activeSession?.projectPath ?: activeProjectDirectory
        refreshConnectivity()
        val directMode = isDirectChatMode()
        if (!_chatUiState.value.isOnline) {
            _chatUiState.update {
                it.copy(
                    errorMessage = if (directMode) {
                        "Device is offline. Reconnect to the internet to chat with your AI provider."
                    } else {
                        "Device is offline. Reconnect to the internet so OpenCode can reach your AI provider."
                    },
                    canRetryLastPrompt = false,
                )
            }
            return
        }

        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!directMode && !health.isServerAlive) {
            _chatUiState.update {
                it.copy(
                    errorMessage = "OpenCode is not ready yet (${health.lifecyclePhase.name.lowercase()}). Wait for startup or open OpenCode Manager to retry/repair.",
                    canRetryLastPrompt = false,
                )
            }
            return
        }

        if (clearComposer) {
            _chatUiState.update { state ->
                if (state.activeChatId == chatSnapshot.activeChatId &&
                    state.pendingDraftToken == chatSnapshot.pendingDraftToken
                ) {
                    state.copy(composerText = "", attachments = emptyList())
                } else state
            }
        }
        val beginTurn: (ChatScreenUiState) -> ChatScreenUiState = { state ->
            state.copy(
                errorMessage = null,
                canRetryLastPrompt = false,
                isStreaming = true,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = if (directMode) "Connecting to AI…" else "Connecting to OpenCode…",
            )
        }
        updateUiForChatSnapshot(chatSnapshot, beginTurn)
        launchTurn(chatSnapshot) {
            val target = resolveActiveModelTarget(chatSnapshot)
            if (target == null) {
                val error = if (directMode) {
                    "No model selected yet. Pick an Infinity Models model or connect an AI provider key in Model Settings."
                } else {
                    "No model selected yet. Pick a free OpenCode model or connect an AI provider key."
                }
                updateUiForChatSnapshot(chatSnapshot) {
                    it.copy(isStreaming = false, streamingStatus = "", errorMessage = error, canRetryLastPrompt = false)
                }
                return@launchTurn
            }

            executeChatTurn(
                prompt = prompt,
                attachments = attachments,
                target = target,
                persistUserMessage = persistUserMessage,
                chatSnapshot = chatSnapshot,
                projectDirectory = projectDirectoryAtDispatch,
            )
        }
    }

    fun retryLastFailedPrompt() {
        val chatSnapshot = _chatUiState.value
        val projectDirectoryAtDispatch = chatSnapshot.activeSession?.projectPath ?: activeProjectDirectory
        val turnKey = chatTurnKey(chatSnapshot) ?: return
        val prompt = lastFailedPromptByChat[turnKey] ?: return
        val atts = lastFailedAttachmentsByChat[turnKey].orEmpty()
        if (chatSnapshot.isStreaming || chatSnapshot.isCreatingSession) return
        updateUiForChatSnapshot(chatSnapshot) {
            it.copy(
                errorMessage = null,
                canRetryLastPrompt = false,
                isStreaming = true,
                streamingText = "",
                streamingStatus = if (isDirectChatMode()) "Retrying…" else "Retrying via OpenCode…",
            )
        }
        launchTurn(chatSnapshot) {
            val target = resolveActiveModelTarget(chatSnapshot)
            if (target == null) {
                updateUiForChatSnapshot(chatSnapshot) {
                    it.copy(isStreaming = false, streamingStatus = "", errorMessage = "Select a model or configure a provider before retrying.", canRetryLastPrompt = true)
                }
                return@launchTurn
            }
            executeChatTurn(
                prompt = prompt,
                attachments = atts,
                target = target,
                persistUserMessage = false,
                chatSnapshot = chatSnapshot,
                projectDirectory = projectDirectoryAtDispatch,
            )
        }
    }

    fun regenerateLastReply() {
        if (_chatUiState.value.isStreaming || _chatUiState.value.isCreatingSession) return
        val chatSnapshot = _chatUiState.value
        val projectDirectoryAtDispatch = chatSnapshot.activeSession?.projectPath ?: activeProjectDirectory
        val chatId = chatSnapshot.activeChatId
        val msgs = chatSnapshot.messages
        val lastUser = msgs.lastOrNull { it.messageRole == MessageRole.USER } ?: return
        val lastAssistant = msgs.lastOrNull { it.messageRole == MessageRole.ASSISTANT }
        val beginRegenerate: (ChatScreenUiState) -> ChatScreenUiState = {
            it.copy(
                errorMessage = null,
                canRetryLastPrompt = false,
                isStreaming = true,
                streamingText = "",
                streamingStatus = "Regenerating reply…",
            )
        }
        if (chatId != null) updateChatTurnUi(chatId, beginRegenerate)

        launchTurn(chatSnapshot) {
            val target = resolveActiveModelTarget(chatSnapshot)
            if (target == null) {
                if (chatId != null) updateChatTurnUi(chatId) {
                    it.copy(isStreaming = false, streamingStatus = "", errorMessage = "Select a model or configure a provider before regenerating.")
                }
                return@launchTurn
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!isDirectChatMode() && !health.isServerAlive) {
                if (chatId != null) updateChatTurnUi(chatId) {
                    it.copy(isStreaming = false, streamingStatus = "", errorMessage = "OpenCode server is not ready yet.")
                }
                return@launchTurn
            }
            if (lastAssistant != null) {
                chatRepo.deleteMessage(lastAssistant.chatLocalId, lastAssistant.id)
            }
            executeChatTurn(
                prompt = lastUser.content,
                attachments = emptyList(),
                target = target,
                persistUserMessage = false,
                chatSnapshot = chatSnapshot,
                projectDirectory = projectDirectoryAtDispatch,
            )
        }
    }

    /**
     * Regenerates the reply to the user prompt preceding [assistantLocalId]: that reply and
     * everything after it is removed locally and the prompt is sent again (mirrors
     * [regenerateLastReply], generalized to any assistant message).
     */
    fun regenerateFromMessage(assistantLocalId: String) {
        if (_chatUiState.value.isStreaming || _chatUiState.value.isCreatingSession) return
        val chatSnapshot = _chatUiState.value
        val projectDirectoryAtDispatch = chatSnapshot.activeSession?.projectPath ?: activeProjectDirectory
        val chatId = chatSnapshot.activeChatId
        val msgs = chatSnapshot.messages
        val idx = msgs.indexOfFirst { it.id == assistantLocalId }
        if (idx < 0) return
        val userMsg = msgs.take(idx).lastOrNull { it.messageRole == MessageRole.USER } ?: return
        val session = chatSnapshot.activeSession ?: return
        val beginRegenerate: (ChatScreenUiState) -> ChatScreenUiState = {
            it.copy(
                errorMessage = null,
                canRetryLastPrompt = false,
                isStreaming = true,
                streamingText = "",
                streamingStatus = "Regenerating reply…",
            )
        }
        if (chatId != null) updateChatTurnUi(chatId, beginRegenerate)

        launchTurn(chatSnapshot) {
            val target = resolveActiveModelTarget(chatSnapshot)
            if (target == null) {
                if (chatId != null) updateChatTurnUi(chatId) {
                    it.copy(isStreaming = false, streamingStatus = "", errorMessage = "Select a model or configure a provider before regenerating.")
                }
                return@launchTurn
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!isDirectChatMode() && !health.isServerAlive) {
                if (chatId != null) updateChatTurnUi(chatId) {
                    it.copy(isStreaming = false, streamingStatus = "", errorMessage = "OpenCode server is not ready yet.")
                }
                return@launchTurn
            }
            msgs.drop(idx).forEach { chatRepo.deleteMessage(session.localId, it.id) }
            executeChatTurn(
                prompt = userMsg.content,
                attachments = emptyList(),
                target = target,
                persistUserMessage = false,
                chatSnapshot = chatSnapshot,
                projectDirectory = projectDirectoryAtDispatch,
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

    private fun stopAllStreams() {
        val snapshot = _chatUiState.value
        // Job keys can include a draft key while its first session is still being created.
        activeStreamJobs.keys.toList().forEach { key -> activeStreamJobs.remove(key)?.cancel() }
        val realChatIds = (snapshot.runningChatIds + snapshot.turnUiByChat.keys).toSet()
        realChatIds.forEach { chatId ->
            val turn = snapshot.turnUiByChat[chatId] ?: ChatTurnUiState()
            updateChatTurnUi(chatId) {
                it.copy(
                    isStreaming = false,
                    streamingText = "",
                    streamingReasoning = "",
                    reasoningStartedAtMs = null,
                    streamingStatus = "",
                    pendingPermission = null,
                    pendingForm = null,
                    activeToolCards = emptyList(),
                )
            }
            if (turn.streamingText.isNotBlank() || turn.activeToolCards.isNotEmpty()) {
                viewModelScope.launch {
                    val session = chatRepo.getSession(chatId)
                    val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                    val remoteId = session?.openCodeSessionId
                    if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                        val password = prefsRepo.ensureServerPassword()
                        openCodeClient.interruptSession(remoteId, port = health.port, password = password)
                    }
                    chatRepo.appendMessage(
                        chatLocalId = chatId,
                        role = MessageRole.ASSISTANT,
                        content = turn.streamingText.ifBlank { "Stopped." },
                        reasoningText = turn.streamingReasoning.takeIf { it.isNotBlank() },
                        reasoningDurationMs = turn.reasoningStartedAtMs?.let {
                            (System.currentTimeMillis() - it).coerceAtLeast(1L)
                        },
                        agentLabel = currentAgentHeaderLabel(snapshot),
                        toolsJson = serializeToolCards(turn.activeToolCards.associateBy { it.id }),
                    )
                }
            } else {
                viewModelScope.launch {
                    val session = chatRepo.getSession(chatId)
                    val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                    val remoteId = session?.openCodeSessionId
                    if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                        val password = prefsRepo.ensureServerPassword()
                        openCodeClient.interruptSession(remoteId, port = health.port, password = password)
                    }
                }
            }
        }
        _chatUiState.update {
            it.copy(
                isStreaming = false,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = "",
                pendingPermission = null,
                pendingForm = null,
                activeToolCards = emptyList(),
                activeTurnChatId = null,
                isCreatingSession = false,
                queuedPrompts = emptyList(),
            )
        }
    }

    fun stopStreaming() {
        val state = _chatUiState.value
        val targetChatId = _activeChatId.value
        val draftToken = state.pendingDraftToken
        val turnKey = targetChatId ?: draftToken?.let { "draft:$it" }
        val session = state.activeSession
        val stopTools = state.activeToolCards
        val partialText = state.streamingText
        val partialReasoning = state.streamingReasoning
        val reasoningStart = state.reasoningStartedAtMs

        // Cancelling by the active key also covers a turn whose session is still being created.
        if (turnKey != null) activeStreamJobs.remove(turnKey)?.cancel()

        if (!state.isStreaming && !state.isCreatingSession) return

        val stopTurn: (ChatScreenUiState) -> ChatScreenUiState = {
            it.copy(
                isStreaming = false,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = "",
                pendingPermission = null,
                pendingForm = null,
                activeToolCards = emptyList(),
                isCreatingSession = false,
            )
        }
        if (targetChatId != null) {
            updateChatTurnUi(targetChatId, stopTurn)
        } else {
            _chatUiState.update(stopTurn)
        }
        _chatUiState.update { current ->
            current.copy(
                queuedPrompts = current.queuedPrompts.filterNot { queued ->
                    if (targetChatId != null) {
                        queued.chatLocalId == targetChatId
                    } else if (draftToken != null) {
                        queued.pendingDraftToken == draftToken
                    } else {
                        false
                    }
                },
            )
        }
        // Stopping this turn frees the stream: dispatch any prompt queued in the
        // currently open chat (other chats' queues stay put per shouldDrainQueuedPrompt).
        drainQueuedPrompt()
        viewModelScope.launch {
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
                    agentLabel = currentAgentHeaderLabel(state),
                    toolsJson = serializeToolCards(stopTools.associateBy { it.id }),
                )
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
        val chatId = _activeChatId.value
        val chatState = _chatUiState.value
        val pending = chatState.pendingPermission ?: return
        val remoteId = pending.sessionId.ifBlank { chatState.activeSession?.openCodeSessionId.orEmpty() }
        if (remoteId.isBlank()) {
            updateUiForTurn(chatId) { it.copy(pendingPermission = null, streamingStatus = "") }
            return
        }
        updateUiForTurn(chatId) {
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
                updateUiForTurn(chatId) { state ->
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
        val chatId = _activeChatId.value
        val form = _chatUiState.value.pendingForm ?: return
        updateUiForTurn(chatId) { it.copy(pendingForm = null, streamingStatus = "Answer sent…") }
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
                updateUiForTurn(chatId) { state ->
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
        val chatId = _activeChatId.value
        val form = _chatUiState.value.pendingForm ?: return
        updateUiForTurn(chatId) { it.copy(pendingForm = null, streamingStatus = "Question cancelled…") }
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

    private suspend fun executeChatTurn(
        prompt: String,
        attachments: List<ComposerAttachment>,
        target: ActiveModelTarget,
        persistUserMessage: Boolean,
        chatSnapshot: ChatScreenUiState,
        projectDirectory: String?,
    ) {
        if (isDirectChatMode()) {
            executeDirectChatTurn(
                prompt = prompt,
                attachments = attachments,
                target = target,
                persistUserMessage = persistUserMessage,
                chatSnapshot = chatSnapshot,
                projectDirectory = projectDirectory,
            )
        } else {
            executeRealOpenCodeTurn(
                prompt = prompt,
                attachments = attachments,
                target = target,
                persistUserMessage = persistUserMessage,
                chatSnapshot = chatSnapshot,
                projectDirectory = projectDirectory,
            )
        }
    }

    private suspend fun buildDirectChatEndpoint(target: ActiveModelTarget): DirectChatEndpoint {
        if (IncludedModels.isIncludedProvider(target.openCodeProviderId)) {
            val token = IncludedModelsManager.ensureFreshAccessToken()
                ?: IncludedModelsManager.session.value?.accessToken
            val baseUrl = IncludedModels.chatProxyBaseUrl()
            if (token.isNullOrBlank() || baseUrl.isBlank() || BuildConfig.SUPABASE_PUBLISHABLE_KEY.isBlank()) {
                throw java.io.IOException(
                    "Infinity Models session is unavailable. Check your internet connection and try again.",
                )
            }
            return DirectChatEndpoint.Included(
                modelId = target.modelId,
                baseUrl = baseUrl,
                accessToken = token,
                publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY,
            )
        }
        val saved = target.savedProvider ?: throw java.io.IOException(
            "This model needs the OpenCode agent, which isn't available on 32-bit ARM phones. " +
                "Select an Infinity Models model or connect an OpenAI-compatible or Anthropic-compatible provider key.",
        )
        val type = saved.providerType
        val base = saved.baseUrl.trim().ifBlank { type.defaultBaseUrl }.trimEnd('/')
        if (base.isBlank()) throw java.io.IOException("Provider base URL is missing.")
        val apiKey = runCatching { providerRepo.decryptApiKey(saved) }.getOrDefault("")
        if (type.requiresApiKey && apiKey.isBlank()) {
            throw java.io.IOException("Provider API key is missing. Add it in Providers.")
        }
        if (type == ProviderType.ANTHROPIC || type == ProviderType.ANTHROPIC_COMPATIBLE) {
            val effectiveBase = when {
                type == ProviderType.ANTHROPIC && !base.endsWith("/v1") -> "$base/v1"
                else -> base
            }
            val messagesUrl = if (effectiveBase.endsWith("/messages")) {
                effectiveBase
            } else {
                "$effectiveBase/messages"
            }
            return DirectChatEndpoint.Anthropic(
                modelId = target.modelId,
                messagesUrl = messagesUrl,
                apiKey = apiKey,
            )
        }
        val effectiveBase = if (type == ProviderType.GEMINI && base.endsWith("/v1beta")) {
            "$base/openai"
        } else {
            base
        }
        return DirectChatEndpoint.OpenAiCompatible(
            modelId = target.modelId,
            chatCompletionsUrl = "$effectiveBase/chat/completions",
            apiKey = apiKey,
        )
    }

    private suspend fun executeDirectChatTurn(
        prompt: String,
        attachments: List<ComposerAttachment>,
        target: ActiveModelTarget,
        persistUserMessage: Boolean,
        chatSnapshot: ChatScreenUiState,
        projectDirectory: String?,
    ) {
        val draftToken = chatSnapshot.pendingDraftToken
        val currentTurnJob = currentCoroutineContext()[Job]
        val attachmentNames = attachments.joinToString(", ") { it.name }
        var localSession = chatSnapshot.activeSession
        if (localSession == null) {
            localSession = chatRepo.createSession(
                openCodeSessionId = null,
                title = ChatRepository.deriveAutoTitle(prompt.ifBlank { attachmentNames }),
                projectName = chatSnapshot.pendingProjectName,
                projectPath = projectDirectory,
                providerId = target.savedProvider?.id ?: target.openCodeProviderId,
                modelId = target.modelId,
                reasoningVariant = chatSnapshot.selectedReasoningVariant,
            )
            bindDraftTurnToChat(draftToken, localSession.localId, currentTurnJob)
            val stillActiveDraft = draftToken != null &&
                _chatUiState.value.pendingDraftToken == draftToken
            if (stillActiveDraft && draftToken != null) {
                _activeChatId.value = localSession.localId
                _chatUiState.update { state ->
                    if (state.pendingDraftToken == draftToken) {
                        val draftTurn = state.rootTurnUi()
                        state.copy(
                            activeChatId = localSession.localId,
                            pendingDraftToken = null,
                            activeSession = localSession,
                            queuedPrompts = state.queuedPrompts.bindDraftPromptsToChat(
                                draftToken = draftToken,
                                chatLocalId = localSession.localId,
                            ),
                            turnUiByChat = state.turnUiByChat + (localSession.localId to draftTurn),
                            runningChatIds = if (draftTurn.isStreaming) {
                                state.runningChatIds + localSession.localId
                            } else {
                                state.runningChatIds
                            },
                        ).projectTurn(localSession.localId)
                    } else state
                }
                prefsRepo.setActiveChatLocalId(localSession.localId)
            } else if (draftToken != null) {
                _chatUiState.update { state ->
                    state.copy(
                        queuedPrompts = state.queuedPrompts.bindDraftPromptsToChat(
                            draftToken = draftToken,
                            chatLocalId = localSession.localId,
                        ),
                    )
                }
            }
        }
        val capturedLocalId = localSession.localId
        if (persistUserMessage) {
            chatRepo.appendMessage(
                chatLocalId = capturedLocalId,
                role = MessageRole.USER,
                content = prompt,
                attachmentNames = attachmentNames,
            )
        }
        lastFailedPromptByChat[capturedLocalId] = prompt
        lastFailedAttachmentsByChat[capturedLocalId] = attachments
        updateChatTurnUi(capturedLocalId) {
            it.copy(
                isStreaming = true,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = if (attachments.isNotEmpty()) "Reading attachments…" else "Connecting to AI…",
                errorMessage = null,
                canRetryLastPrompt = false,
                pendingPermission = null,
                activeToolCards = emptyList(),
                pendingForm = null,
            )
        }

        val endpoint = try {
            buildDirectChatEndpoint(target)
        } catch (t: Throwable) {
            val error = t.message ?: "Direct chat is not available for this model."
            updateChatTurnUi(capturedLocalId) {
                it.copy(
                    isStreaming = false,
                    streamingStatus = "",
                    errorMessage = error,
                    canRetryLastPrompt = true,
                )
            }
            activeStreamJobs.remove(capturedLocalId)
            drainQueuedPrompt()
            return
        }

        val readAttachments: List<OpenCodeAttachment> = if (attachments.isEmpty()) {
            emptyList()
        } else {
            withTimeoutOrNull(15_000L) {
                withContext(Dispatchers.IO) {
                    providerSyncDelegate.readAttachmentsSafely(attachments, maxImageBytes = 900_000)
                }
            } ?: run {
                EnvironmentCoordinator.appendLog(
                    "CHAT",
                    "Direct chat attachment read timed out; sending the prompt without attachments.",
                    isError = true,
                )
                emptyList()
            }
        }
        val attachmentContext = DirectChatPayload.buildAttachmentContext(readAttachments)
        val enrichedPrompt = DirectChatPayload.mergePrompt(prompt, attachmentContext.promptSuffix)

        val activeCustomAgent = chatSnapshot.customAgents.firstOrNull {
            it.id == chatSnapshot.selectedCustomAgentId
        }
        val systemPrompt = DirectChatPayload.buildSystemPrompt(
            mode = chatSnapshot.agentMode,
            customAgent = activeCustomAgent,
            policy = chatSnapshot.permissionPolicy,
        )
        val historyMessages = runCatching { chatRepo.getMessages(capturedLocalId) }.getOrDefault(emptyList())
            .filter { msg ->
                (msg.messageRole == MessageRole.USER || msg.messageRole == MessageRole.ASSISTANT) &&
                    !msg.isError &&
                    (msg.content.isNotBlank() ||
                        (msg.messageRole == MessageRole.USER && msg.attachmentNames.isNotBlank()))
            }
            .takeLast(40)
            .map {
                DirectChatMessage(
                    role = if (it.messageRole == MessageRole.USER) "user" else "assistant",
                    content = it.content,
                )
            }
            .toMutableList()
        val currentUserMessage = DirectChatMessage(
            role = "user",
            content = enrichedPrompt,
            images = attachmentContext.images,
        )
        if (historyMessages.lastOrNull()?.role == "user") {
            historyMessages[historyMessages.lastIndex] = currentUserMessage
        } else {
            historyMessages.add(currentUserMessage)
        }
        val requestMessages = buildList {
            if (systemPrompt.isNotBlank()) add(DirectChatMessage("system", systemPrompt))
            addAll(historyMessages)
        }
        updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = "Connecting to AI…") }

        val timeoutSec = prefsRepo.getSnapshot().responseTimeoutSec
        val stream = directChatClient.stream(endpoint, requestMessages).let { source ->
            if (timeoutSec > 0) source.timeout(timeoutSec.seconds) else source
        }
        val text = StringBuilder()
        val reasoning = StringBuilder()
        var inputTokens: Long? = null
        var outputTokens: Long? = null
        var failedMessage: String? = null
        var completed = false
        try {
            stream.collect { event ->
                when (event) {
                    is DirectChatEvent.TextDelta -> {
                        text.append(event.delta)
                        updateChatTurnUi(capturedLocalId) {
                            it.copy(streamingText = text.toString(), streamingStatus = "Streaming…")
                        }
                    }
                    is DirectChatEvent.ReasoningDelta -> {
                        reasoning.append(event.delta)
                        updateChatTurnUi(capturedLocalId) {
                            it.copy(streamingReasoning = reasoning.toString(), streamingStatus = "Thinking…")
                        }
                    }
                    is DirectChatEvent.Completed -> {
                        completed = true
                        inputTokens = event.inputTokens
                        outputTokens = event.outputTokens
                    }
                    is DirectChatEvent.Failed -> {
                        failedMessage = event.message
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            failedMessage = "The model stopped responding for ${timeoutSec}s. Try again later or pick another model."
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            failedMessage = t.message ?: "Direct chat stream failed."
        }

        val finalText = text.toString()
        val finalReasoning = reasoning.toString().takeIf { it.isNotBlank() }
        val agentLabel = currentAgentHeaderLabel(chatSnapshot)
        if (failedMessage == null && (completed || finalText.isNotBlank())) {
            if (finalText.isNotBlank()) {
                chatRepo.appendMessage(
                    chatLocalId = capturedLocalId,
                    role = MessageRole.ASSISTANT,
                    content = finalText,
                    reasoningText = finalReasoning,
                    agentLabel = agentLabel,
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                )
            }
            if (prefsRepo.getSnapshot().hapticsEnabled) buzzTurnComplete()
            lastFailedPromptByChat.remove(capturedLocalId)
            lastFailedAttachmentsByChat.remove(capturedLocalId)
            updateChatTurnUi(capturedLocalId) {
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
        } else {
            if (finalText.isNotBlank()) {
                chatRepo.appendMessage(
                    chatLocalId = capturedLocalId,
                    role = MessageRole.ASSISTANT,
                    content = finalText,
                    reasoningText = finalReasoning,
                    agentLabel = agentLabel,
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                )
            }
            val error = IncludedModelErrors.humanize(failedMessage)
                ?: failedMessage
                ?: "Direct chat failed. Check your internet connection and try again."
            updateChatTurnUi(capturedLocalId) {
                it.copy(
                    isStreaming = false,
                    streamingText = "",
                    streamingReasoning = "",
                    reasoningStartedAtMs = null,
                    streamingStatus = "",
                    pendingPermission = null,
                    errorMessage = error,
                    canRetryLastPrompt = true,
                )
            }
        }
        activeStreamJobs.remove(capturedLocalId)
        drainQueuedPrompt()
    }

    private suspend fun executeRealOpenCodeTurn(
        prompt: String,
        attachments: List<ComposerAttachment>,
        target: ActiveModelTarget,
        persistUserMessage: Boolean,
        chatSnapshot: ChatScreenUiState,
        projectDirectory: String?,
    ) {
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        val password = prefsRepo.ensureServerPassword()
        val turnKey = chatTurnKey(chatSnapshot)
        val draftToken = chatSnapshot.pendingDraftToken
        val turnDirectory = projectDirectory
        val currentTurnJob = currentCoroutineContext()[Job]

        // Persist the user's bubble immediately when this chat already has a local session so
        // it is visible while provider/session setup runs; new drafts persist it once the
        // local Room session is created during setup.
        var userMessagePersisted = false
        val earlySession = chatSnapshot.activeSession
        if (persistUserMessage && earlySession != null) {
            chatRepo.appendMessage(
                chatLocalId = earlySession.localId,
                role = MessageRole.USER,
                content = prompt,
                attachmentNames = attachments.joinToString(", ") { it.name },
            )
            userMessagePersisted = true
        }

        // Keep the PRoot guest's /etc/resolv.conf aligned with the phone's active-network DNS
        // so provider requests (e.g. Supabase Edge Functions) don't fail on networks whose
        // public DNS answers are intercepted or wrong. Bounded so a stalled helper can never
        // block the turn before streaming starts.
        val dnsSynced = withTimeoutOrNull(5_000L) {
            withContext(Dispatchers.IO) {
                runCatching { prootRunner.syncGuestDns(prefsRepo.getSnapshot().selectedDistro) }
            }
        }
        if (dnsSynced == null) {
            EnvironmentCoordinator.appendLog(
                "CHAT",
                "Guest DNS sync timed out; continuing with existing resolver.",
                isError = true,
            )
        }

        // 0. Included models need the hidden provider + fresh Supabase session credential in
        // OpenCode before the session/model call. Only this provider path touches Supabase; BYOK
        // and OpenCode free models are never blocked by an unreachable included-models backend.
        if (IncludedModels.isIncludedProvider(target.openCodeProviderId)) {
            // Never let a stalled/unreachable models backend or a busy provider-config lock
            // keep the turn on "Connecting to OpenCode…" forever. Continue with the existing
            // OpenCode config after the bound; provider errors still surface through the stream.
            val includedSync = withTimeoutOrNull(15_000L) {
                runCatching {
                    providerConfigMutex.withLock {
                        providerSyncDelegate.syncIncludedProviderToOpenCode()
                    }
                }
            }
            if (includedSync == null) {
                EnvironmentCoordinator.appendLog(
                    "CHAT",
                    "Included provider sync timed out; continuing with existing OpenCode config.",
                    isError = true,
                )
            } else {
                includedSync.onFailure { t ->
                    EnvironmentCoordinator.appendLog(
                        "CHAT",
                        "Included provider sync warning: ${t.javaClass.simpleName}",
                        isError = true,
                    )
                }
            }
        }

        // 1. If backed by a user-saved Room provider, sync config & encrypted credential to OpenCode.
        if (target.savedProvider != null) {
            val syncResult = withTimeoutOrNull(25_000L) {
                providerConfigMutex.withLock {
                    providerSyncDelegate.syncProviderToOpenCode(target.savedProvider, password)
                }
            }
            if (syncResult == null) {
                failTurnSetup(
                    chatSnapshot = chatSnapshot,
                    turnKey = turnKey,
                    prompt = prompt,
                    attachments = attachments,
                    message = "Timed out preparing ${target.savedProvider.name} in OpenCode. " +
                        "Open OpenCode Manager to check the server, then retry.",
                )
                return
            }
            if (syncResult.isFailure) {
                failTurnSetup(
                    chatSnapshot = chatSnapshot,
                    turnKey = turnKey,
                    prompt = prompt,
                    attachments = attachments,
                    message = syncResult.exceptionOrNull()?.message
                        ?: "Failed to configure provider in OpenCode.",
                )
                return
            }
        }

        // 2. Ensure a real OpenCode session exists and is linked to a Room ChatSessionEntity.
        var localSession = chatSnapshot.activeSession
        if (localSession == null) {
            updateUiForChatSnapshot(chatSnapshot) {
                it.copy(streamingStatus = "Creating OpenCode session…")
            }
            val remote = withTimeoutOrNull(12_000L) {
                openCodeClient.createSession(
                    title = ChatRepository.deriveAutoTitle(prompt),
                    openCodeProviderId = target.openCodeProviderId,
                    modelId = target.modelId,
                    directory = turnDirectory,
                    permissions = currentSessionRules(chatSnapshot),
                    port = health.port,
                    password = password,
                )
            } ?: OpenCodeSessionResult(
                success = false,
                error = "OpenCode did not respond while creating a session. Restart or repair OpenCode in OpenCode Manager, then retry.",
            )
            if (!remote.success || remote.sessionId == null) {
                failTurnSetup(
                    chatSnapshot = chatSnapshot,
                    turnKey = turnKey,
                    prompt = prompt,
                    attachments = attachments,
                    message = remote.error ?: "Could not create OpenCode session.",
                )
                return
            }
            localSession = chatRepo.createSession(
                openCodeSessionId = remote.sessionId,
                title = ChatRepository.deriveAutoTitle(prompt),
                projectName = chatSnapshot.pendingProjectName,
                projectPath = turnDirectory,
                providerId = target.savedProvider?.id ?: target.openCodeProviderId,
                modelId = target.modelId,
                reasoningVariant = chatSnapshot.selectedReasoningVariant,
            )
            bindDraftTurnToChat(draftToken, localSession.localId, currentTurnJob)
            val stillActiveDraft = draftToken != null &&
                _chatUiState.value.pendingDraftToken == draftToken
            if (stillActiveDraft && draftToken != null) {
                _activeChatId.value = localSession.localId
                _chatUiState.update { state ->
                    if (state.pendingDraftToken == draftToken) {
                        val draftTurn = state.rootTurnUi()
                        state.copy(
                            activeChatId = localSession.localId,
                            pendingDraftToken = null,
                            activeSession = localSession,
                            queuedPrompts = state.queuedPrompts.bindDraftPromptsToChat(
                                draftToken = draftToken,
                                chatLocalId = localSession.localId,
                            ),
                            turnUiByChat = state.turnUiByChat + (localSession.localId to draftTurn),
                            runningChatIds = if (draftTurn.isStreaming) {
                                state.runningChatIds + localSession.localId
                            } else {
                                state.runningChatIds
                            },
                        ).projectTurn(localSession.localId)
                    } else state
                }
                prefsRepo.setActiveChatLocalId(localSession.localId)
            } else if (draftToken != null) {
                // The user looked at another chat while this draft's session was being
                // created. Its queued prompts still belong to the new Room chat, not the draft.
                _chatUiState.update { state ->
                    state.copy(
                        queuedPrompts = state.queuedPrompts.bindDraftPromptsToChat(
                            draftToken = draftToken,
                            chatLocalId = localSession.localId,
                        ),
                    )
                }
            }
        } else if (localSession.openCodeSessionId.isNullOrBlank()) {
            val sessionTitle = localSession.title
            updateUiForChatSnapshot(chatSnapshot) {
                it.copy(streamingStatus = "Creating OpenCode session…")
            }
            val remote = withTimeoutOrNull(12_000L) {
                openCodeClient.createSession(
                    title = sessionTitle,
                    openCodeProviderId = target.openCodeProviderId,
                    modelId = target.modelId,
                    directory = turnDirectory,
                    permissions = currentSessionRules(chatSnapshot),
                    port = health.port,
                    password = password,
                )
            } ?: OpenCodeSessionResult(
                success = false,
                error = "OpenCode did not respond while attaching a session. Restart or repair OpenCode in OpenCode Manager, then retry.",
            )
            if (!remote.success || remote.sessionId == null) {
                failTurnSetup(
                    chatSnapshot = chatSnapshot,
                    turnKey = turnKey,
                    prompt = prompt,
                    attachments = attachments,
                    message = remote.error ?: "Could not attach OpenCode session.",
                )
                return
            }
            chatRepo.updateOpenCodeSessionId(localSession.localId, remote.sessionId)
            localSession = localSession.copy(openCodeSessionId = remote.sessionId)
            _chatUiState.update { state ->
                if (state.activeChatId == localSession.localId) {
                    state.copy(
                        activeSession = localSession,
                        isSessionMissingOnServer = false,
                        missingSessionMessage = null,
                    )
                } else state
            }
        } else {
            // Ensure active session uses the currently selected model.
            updateUiForChatSnapshot(chatSnapshot) {
                it.copy(streamingStatus = "Preparing model…")
            }
            withTimeoutOrNull(8_000L) {
                openCodeClient.switchSessionModel(
                    sessionId = localSession.openCodeSessionId,
                    openCodeProviderId = target.openCodeProviderId,
                    modelId = target.modelId,
                    port = health.port,
                    password = password,
                )
            }
        }

        val remoteSessionId = localSession.openCodeSessionId ?: return

        // 3. Persist the user message in Room before streaming begins (unless already saved
        // early for an existing chat above).
        if (persistUserMessage && !userMessagePersisted) {
            chatRepo.appendMessage(
                chatLocalId = localSession.localId,
                role = MessageRole.USER,
                content = prompt,
                attachmentNames = attachments.joinToString(", ") { it.name },
            )
        }

        // 4. Read attachment bytes on IO dispatcher (bounded per file to protect memory and
        // bounded in time so a stuck content provider cannot stall the turn).
        val openCodeAttachments = withTimeoutOrNull(15_000L) {
            withContext(Dispatchers.IO) {
                providerSyncDelegate.readAttachmentsSafely(attachments)
            }
        } ?: run {
            EnvironmentCoordinator.appendLog(
                "CHAT",
                "Attachment read timed out; sending the prompt without attachments.",
                isError = true,
            )
            emptyList()
        }

        // 5. Subscribe to real OpenCode SSE event stream and send prompt.
        val capturedLocalId = localSession.localId
        if (turnKey != null && turnKey != capturedLocalId) {
            lastFailedPromptByChat.remove(turnKey)
            lastFailedAttachmentsByChat.remove(turnKey)
        }
        lastFailedPromptByChat[capturedLocalId] = prompt
        lastFailedAttachmentsByChat[capturedLocalId] = attachments

        // Recover a permission an earlier interrupted/dead turn left pending on this
        // session: the live stream only reports asks that happen from now on, and an
        // unanswered ask would hang this turn behind the old one forever.
        val recovered = withTimeoutOrNull(8_000L) {
            openCodeClient.fetchPendingPermissions(
                sessionId = remoteSessionId,
                port = health.port,
                password = password,
            )
        }?.getOrNull().orEmpty().firstOrNull()
        // Kept across the turn-start reset below: publishing the recovered ask here and
        // then resetting pendingPermission to null in that reset erased it again, so the
        // user was never shown the approval the turn was blocked on.
        var recoveredPending: PendingPermission? = null
        if (recovered != null) {
            when (chatSnapshot.permissionPolicy) {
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
                else -> {
                    recoveredPending = PendingPermission(
                        requestId = recovered.requestId,
                        sessionId = recovered.sessionId.ifBlank { remoteSessionId },
                        action = recovered.action,
                        resources = recovered.resources,
                        message = recovered.message,
                    )
                    updateChatTurnUi(capturedLocalId) {
                        it.copy(
                            pendingPermission = recoveredPending,
                            streamingStatus = "Waiting for your approval…",
                        )
                    }
                }
            }
        }

        val capturedAgentLabel = currentAgentHeaderLabel(chatSnapshot)
        val selectedVariant = chatSnapshot.selectedReasoningVariant
        val previousTurnJob = activeStreamJobs[capturedLocalId]
        if (previousTurnJob != null && previousTurnJob !== currentTurnJob) {
            previousTurnJob.cancel()
        }
        updateChatTurnUi(capturedLocalId) {
            it.copy(
                isStreaming = true,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = if (recoveredPending != null) {
                    "Waiting for your approval…"
                } else {
                    "Connecting to OpenCode…"
                },
                errorMessage = null,
                canRetryLastPrompt = false,
                // Preserve a permission recovered above; only stale asks from an earlier
                // turn (recoveredPending == null) are cleared by this reset.
                pendingPermission = recoveredPending,
                activeToolCards = emptyList(),
                pendingForm = null,
            )
        }
        val streamJob = viewModelScope.launch {
            val turnJob = coroutineContext[Job]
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

            val activeCustomAgent = chatSnapshot.customAgents.firstOrNull {
                it.id == chatSnapshot.selectedCustomAgentId
            }
            val effectivePrompt = buildPromptWithModeAndPermissions(
                prompt = prompt,
                mode = chatSnapshot.agentMode,
                policy = chatSnapshot.permissionPolicy,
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
            var receivedAnyEvent = false
            var retryCount = 0
            var forcedFailureMessage: String? = null
            var stallNoticeText: String? = null
            var collectorFailed = false
            val prefsSnapshot = prefsRepo.getSnapshot()
            val stallLimitMs = prefsSnapshot.responseTimeoutSec.toLong() * 1000L
            val completionHapticsOn = prefsSnapshot.hapticsEnabled
            updateChatTurnUi(capturedLocalId) { it.copy(activeToolCards = emptyList(), pendingForm = null) }
            val toolCards = LinkedHashMap<String, ToolCardUiState>()
            val permissionToolByRequest = LinkedHashMap<String, String>()
            fun publishToolCards() {
                updateChatTurnUi(capturedLocalId) { it.copy(activeToolCards = toolCards.values.toList()) }
            }

            launch {
                while (isActive) {
                    delay(5_000L)
                    if (terminalHandled || forcedFailureMessage != null) break
                    val quietMs = System.currentTimeMillis() - lastActivityMs
                    if (StallWatchdogPolicy.initialConnectTimedOut(quietMs, receivedAnyEvent)) {
                        // Never leave the UI stuck on "Connecting to OpenCode…" when the
                        // loopback server is hung/unreachable or never emits a stream event.
                        forcedFailureMessage =
                            "OpenCode did not respond on 127.0.0.1:${health.port}. " +
                                "Restart or repair OpenCode in OpenCode Manager, then retry."
                        viewModelScope.launch {
                            openCodeClient.interruptSession(
                                sessionId = remoteSessionId,
                                port = health.port,
                                password = password,
                            )
                        }
                        if (!terminalHandled) turnJob?.cancel()
                        break
                    }
                    when (StallWatchdogPolicy.decide(quietMs, waitingOnModel, stallLimitMs)) {
                        StallWatchdogPolicy.Verdict.TIMEOUT -> {
                            forcedFailureMessage =
                                "The model stopped responding for ${stallLimitMs / 1000}s. " +
                                    "Try again later or pick another model."
                            // Do not block the watchdog on an unresponsive loopback server.
                            viewModelScope.launch {
                                openCodeClient.interruptSession(
                                    sessionId = remoteSessionId,
                                    port = health.port,
                                    password = password,
                                )
                            }
                            // Short grace for the server's interrupted event to finalize the turn;
                            // if it never comes, cancel the collector and finalize below.
                            delay(5_000L)
                            if (!terminalHandled) turnJob?.cancel()
                            break
                        }
                        StallWatchdogPolicy.Verdict.NOTICE -> {
                            val notice = "${ChatStatusLabels.WAITING_FOR_MODEL} (${quietMs / 1000}s)"
                            stallNoticeText = notice
                            updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = notice) }
                        }
                        StallWatchdogPolicy.Verdict.NONE -> {
                            val shown = stallNoticeText
                            if (shown != null) {
                                stallNoticeText = null
                                updateChatTurnUi(capturedLocalId) { state ->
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
                receivedAnyEvent = true
                waitingOnModel = true
                when (event) {
                    is OpenCodeStreamEvent.Connected -> {
                        updateChatTurnUi(capturedLocalId) {
                            it.copy(streamingStatus = ChatStatusLabels.WAITING_FOR_RESPONSE)
                        }
                    }
                    is OpenCodeStreamEvent.Status -> {
                        when {
                            event.label.startsWith("Running ") ||
                                event.label == "Compacting conversation…" -> {
                                // A tool (or compaction) is working: silence is legitimate.
                                waitingOnModel = false
                                updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = event.label) }
                            }
                            StallWatchdogPolicy.isRetryLabel(event.label) -> {
                                retryCount++
                                val detail = event.label.removePrefix("Retrying").trim()
                                    .trim(':').trim().trim('…').trim()
                                val retryText = "Retrying (attempt $retryCount/${StallWatchdogPolicy.MAX_RETRIES})" +
                                    if (detail.isBlank()) "…" else ": $detail"
                                updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = retryText) }
                                if (retryCount > StallWatchdogPolicy.MAX_RETRIES) {
                                    forcedFailureMessage =
                                        "Gave up after ${StallWatchdogPolicy.MAX_RETRIES} retries — the provider kept failing. " +
                                            "Try again later or pick another model."
                                    openCodeClient.interruptSession(
                                        sessionId = remoteSessionId,
                                        port = health.port,
                                        password = password,
                                    )
                                    turnJob?.cancel()
                                }
                            }
                            else -> {
                                updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = event.label) }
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
                        updateChatTurnUi(capturedLocalId) {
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
                            updateChatTurnUi(capturedLocalId) {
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
                                updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = "Approved: ${event.action}…") }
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
                                        updateChatTurnUi(capturedLocalId) { state ->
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
                                updateChatTurnUi(capturedLocalId) { it.copy(streamingStatus = "Denied by Read-only mode: ${event.action}…") }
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
                                        updateChatTurnUi(capturedLocalId) { state ->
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
                                updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) { state ->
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
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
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
                        lastFailedPromptByChat.remove(capturedLocalId)
                        lastFailedAttachmentsByChat.remove(capturedLocalId)
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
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
                        updateChatTurnUi(capturedLocalId) {
                            it.copy(
                                isStreaming = false,
                                streamingText = "",
                                streamingReasoning = "",
                                reasoningStartedAtMs = null,
                                streamingStatus = "",
                                pendingPermission = null,
                                errorMessage = IncludedModelErrors.humanize(event.message),
                                canRetryLastPrompt = !event.sessionNotFound,
                                isSessionMissingOnServer = event.sessionNotFound,
                                missingSessionMessage = if (event.sessionNotFound) {
                                    "This chat's OpenCode session is no longer available on the server. Continue in a new session to keep messaging."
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
                    updateChatTurnUi(capturedLocalId) {
                        it.copy(
                            isStreaming = false,
                            streamingText = "",
                            streamingReasoning = "",
                            reasoningStartedAtMs = null,
                            streamingStatus = "",
                            pendingPermission = null,
                            errorMessage = IncludedModelErrors.humanize(t.message) ?: "Chat stream failed. Please retry.",
                            canRetryLastPrompt = true,
                        )
                    }
                } else {
                    updateChatTurnUi(capturedLocalId) {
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
                    (collectorFailed || forcedFailureMessage != null ||
                        _chatUiState.value.turnUiByChat[capturedLocalId]?.isStreaming == true)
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
                updateChatTurnUi(capturedLocalId) { state ->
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
            // Always attempt the drain (even after a collector failure): the health gate
            // inside drainQueuedPrompt keeps the prompt queued while the server is down
            // instead of stranding it forever after a failed stream.
            drainQueuedPrompt()
        }
        activeStreamJobs[capturedLocalId] = streamJob
        if (turnKey != null && turnKey != capturedLocalId && activeStreamJobs[turnKey] === currentTurnJob) {
            activeStreamJobs.remove(turnKey)
        }
        streamJob.invokeOnCompletion {
            if (activeStreamJobs[capturedLocalId] === streamJob) activeStreamJobs.remove(capturedLocalId)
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

    private fun currentAgentHeaderLabel(state: ChatScreenUiState = _chatUiState.value): String {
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
        activeStreamJobs.remove(localId)?.cancel()
        lastFailedPromptByChat.remove(localId)
        lastFailedAttachmentsByChat.remove(localId)
        updateChatTurnUi(localId) {
            it.copy(
                isStreaming = false,
                streamingText = "",
                streamingReasoning = "",
                reasoningStartedAtMs = null,
                streamingStatus = "",
                errorMessage = null,
                canRetryLastPrompt = false,
                isSessionMissingOnServer = false,
                missingSessionMessage = null,
                pendingPermission = null,
                activeToolCards = emptyList(),
                pendingForm = null,
            )
        }
        _chatUiState.update { state ->
            state.copy(
                queuedPrompts = state.queuedPrompts.filter { it.chatLocalId != localId },
                turnUiByChat = state.turnUiByChat - localId,
                runningChatIds = state.runningChatIds - localId,
            )
        }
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
        viewModelScope.launch {
            val source = chatRepo.getSession(sourceLocalId) ?: return@launch
            val resolvedTitle = customTitle
                ?.trim()
                ?.take(80)
                ?.ifBlank { null }
                ?: ChatRepository.defaultForkTitle(source.title)

            // Always create a BRAND-NEW OpenCode session when the server is alive; NEVER reuse source.openCodeSessionId.
            // 32-bit direct chat is local-only and never talks to an OpenCode server.
            var freshRemoteSessionId: String? = null
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!isDirectChatMode() && health.isServerAlive) {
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
            _chatUiState.update { state ->
                applySessionModelSelection(state, forked).copy(
                    pendingProjectName = forked.projectName,
                    composerText = "",
                    attachments = emptyList(),
                    errorMessage = null,
                    canRetryLastPrompt = false,
                    isSessionMissingOnServer = false,
                    missingSessionMessage = null,
                    isCreatingSession = false,
                ).projectTurn(forked.localId)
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

    private suspend fun resolveActiveModelTarget(
        chatState: ChatScreenUiState = _chatUiState.value,
    ) = catalogDelegate.resolveActiveModelTarget(activeProjectId, chatState)

    private suspend fun resolveSelectedProvider(
        chatState: ChatScreenUiState = _chatUiState.value,
    ): ProviderConfigEntity? {
        val selectedId = chatState.selectedProviderId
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
