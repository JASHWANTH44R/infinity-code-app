package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.mcp.McpDialogState
import com.infinitycode.mcp.McpDraft
import com.infinitycode.mcp.McpPresetSpec
import com.infinitycode.mcp.McpPresets
import com.infinitycode.mcp.McpScreenLogic
import com.infinitycode.mcp.McpScreenMessage
import com.infinitycode.mcp.McpScreenState
import com.infinitycode.mcp.McpServer
import com.infinitycode.mcp.McpServerStore
import com.infinitycode.mcp.ReaPresetSnapshot
import com.infinitycode.mcp.RootfsMcpServerStore
import com.infinitycode.mcp.local.LocalMcpRuntime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State holder for the OpenCode MCP servers page. All repository work happens on [ioDispatcher];
 * the class itself has no Android UI dependencies, so it can be exercised with a fake store.
 */
class McpServersViewModel(
    private val store: McpServerStore,
    private val dbServerNamesProvider: suspend () -> Set<String>,
    private val savedState: SavedStateHandle? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val localEndpointProvider: () -> Pair<Int, String> = { 0 to "" },
    private val reaSnapshotProvider: suspend () -> ReaPresetSnapshot = { ReaPresetSnapshot() },
) : ViewModel() {

    private val _state = MutableStateFlow(McpScreenState())
    val state: StateFlow<McpScreenState> = _state.asStateFlow()

    private val _messages = Channel<McpScreenMessage>(Channel.BUFFERED)
    val messages: Flow<McpScreenMessage> = _messages.receiveAsFlow()

    init {
        restoreDialog()
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            loadInternal()
        }
    }

    /** Loads on screen open; a running load is left alone. */
    fun onScreenOpened() = refresh()

    fun refresh() = reload()

    fun openAdd() {
        val dialog = McpScreenLogic.dialogForAdd()
        _state.update { it.copy(dialog = dialog) }
        persistDialog(dialog)
    }

    fun openPreset(spec: McpPresetSpec) {
        if (McpPresets.isAdded(spec, _state.value.servers)) return
        val (port, deviceKey) = localEndpointProvider()
        val dialog = McpScreenLogic.dialogForPreset(spec, port, deviceKey) ?: return
        _state.update { it.copy(dialog = dialog) }
        persistDialog(dialog)
    }

    fun openEdit(server: McpServer) {
        if (!McpScreenLogic.rowFor(server, _state.value.dbServerNames).canEdit) return
        val dialog = McpScreenLogic.dialogForEdit(server) ?: return
        _state.update { it.copy(dialog = dialog) }
        persistDialog(dialog)
    }

    fun updateDraft(draft: McpDraft) {
        val dialog = _state.value.dialog ?: return
        if (dialog.saving) return
        val updated = dialog.copy(draft = draft, errorDetail = null)
        _state.update { it.copy(dialog = updated) }
        persistDialog(updated)
    }

    fun switchTransport(remote: Boolean) {
        val dialog = _state.value.dialog ?: return
        if (dialog.saving) return
        val updated = McpScreenLogic.withTransport(dialog, remote)
        _state.update { it.copy(dialog = updated) }
        persistDialog(updated)
    }

    fun dismissDialog() {
        val dialog = _state.value.dialog ?: return
        if (dialog.saving) return
        _state.update { it.copy(dialog = null) }
        persistDialog(null)
    }

    fun save() {
        val dialog = _state.value.dialog ?: return
        if (dialog.saving || !dialog.canSave) return
        val saving = dialog.copy(saving = true, errorDetail = null)
        _state.update { it.copy(dialog = saving) }
        persistDialog(saving)
        viewModelScope.launch {
            val result = withContext(ioDispatcher) { store.upsert(dialog.draft) }
            result.fold(
                onSuccess = {
                    _state.update { it.copy(dialog = null) }
                    persistDialog(null)
                    emit(McpScreenMessage.Saved(dialog.draft.name.trim()))
                    reload()
                },
                onFailure = { error ->
                    val detail = McpScreenLogic.sanitizeFailure(error.message, dialog.draft)
                    val failed = saving.copy(saving = false, errorDetail = detail)
                    _state.update { it.copy(dialog = failed) }
                    persistDialog(failed)
                    emit(McpScreenMessage.SaveFailed(detail))
                },
            )
        }
    }

    fun setEnabled(name: String, enabled: Boolean) {
        if (_state.value.busyToggleName != null) return
        _state.update { it.copy(busyToggleName = name) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) { store.setEnabled(name, enabled) }
            _state.update { it.copy(busyToggleName = null) }
            result.fold(
                onSuccess = {
                    emit(if (enabled) McpScreenMessage.Enabled(name) else McpScreenMessage.Disabled(name))
                },
                onFailure = { error ->
                    emit(McpScreenMessage.ToggleFailed(name, McpScreenLogic.sanitizeFailure(error.message, null)))
                },
            )
            reload()
        }
    }

    fun requestRemove(name: String) {
        val server = _state.value.servers.firstOrNull { it.name == name } ?: return
        if (!McpScreenLogic.rowFor(server, _state.value.dbServerNames).canDelete) return
        _state.update { it.copy(pendingRemoveName = name) }
    }

    fun cancelRemove() {
        _state.update { it.copy(pendingRemoveName = null) }
    }

    fun confirmRemove() {
        val name = _state.value.pendingRemoveName ?: return
        _state.update { it.copy(pendingRemoveName = null) }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) { store.remove(name) }
            result.fold(
                onSuccess = { emit(McpScreenMessage.Removed(name)) },
                onFailure = { error ->
                    emit(McpScreenMessage.RemoveFailed(McpScreenLogic.sanitizeFailure(error.message, null)))
                },
            )
            reload()
        }
    }

    private var pendingReload = false

    private fun reload() {
        if (_state.value.loading) {
            pendingReload = true
            return
        }
        pendingReload = false
        _state.update { it.copy(loading = true, loadError = null) }
        viewModelScope.launch { loadInternal() }
    }

    private suspend fun loadInternal() {
        val names = runCatching { withContext(ioDispatcher) { dbServerNamesProvider() } }
            .getOrDefault(emptySet())
        val reaSnapshot = runCatching { withContext(ioDispatcher) { reaSnapshotProvider() } }
            .getOrDefault(ReaPresetSnapshot())
        val result = withContext(ioDispatcher) { store.list() }
        result.fold(
            onSuccess = { servers ->
                _state.update {
                    it.copy(
                        loading = false,
                        servers = servers,
                        dbServerNames = names,
                        reaInstalled = reaSnapshot.installedComponents,
                        reaMcpFingerprints = reaSnapshot.fingerprints,
                        loadError = null,
                    )
                }
            },
            onFailure = { error ->
                val detail = McpScreenLogic.sanitizeFailure(error.message, null)
                _state.update {
                    it.copy(
                        loading = false,
                        dbServerNames = names,
                        reaInstalled = reaSnapshot.installedComponents,
                        reaMcpFingerprints = reaSnapshot.fingerprints,
                        loadError = detail,
                    )
                }
            },
        )
        if (pendingReload) {
            pendingReload = false
            reload()
        }
    }

    private fun emit(message: McpScreenMessage) {
        _messages.trySend(message)
    }

    private fun persistDialog(dialog: McpDialogState?) {
        val handle = savedState ?: return
        if (dialog == null) {
            handle[KEY_OPEN] = false
            return
        }
        handle[KEY_OPEN] = true
        handle[KEY_NAME] = dialog.draft.name
        handle[KEY_REMOTE] = dialog.draft.remote
        handle[KEY_URL] = dialog.draft.url
        handle[KEY_HEADERS] = dialog.draft.headers
        handle[KEY_COMMAND] = dialog.draft.command
        handle[KEY_ENV] = dialog.draft.env
        handle[KEY_IS_NEW] = dialog.draft.isNew
    }

    private fun restoreDialog() {
        val handle = savedState ?: return
        if (handle.get<Boolean>(KEY_OPEN) != true) return
        val draft = McpDraft(
            name = handle[KEY_NAME] ?: "",
            remote = handle[KEY_REMOTE] ?: true,
            url = handle[KEY_URL] ?: "",
            headers = handle[KEY_HEADERS] ?: "",
            command = handle[KEY_COMMAND] ?: "",
            env = handle[KEY_ENV] ?: "",
            isNew = handle[KEY_IS_NEW] ?: true,
        )
        _state.value = _state.value.copy(dialog = McpDialogState(draft = draft))
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val application = this[APPLICATION_KEY] as Application
                McpServersViewModel(
                    store = RootfsMcpServerStore(application),
                    dbServerNamesProvider = {
                        InfinityDatabase.getInstance(application)
                            .mcpServerDao()
                            .getAll()
                            .map { it.name }
                            .toSet()
                    },
                    savedState = createSavedStateHandle(),
                    localEndpointProvider = {
                        LocalMcpRuntime.port to LocalMcpRuntime.deviceKey(application)
                    },
                    reaSnapshotProvider = {
                        val prefs = InstallPreferencesRepository(application).getSnapshot()
                        ReaPresetSnapshot(
                            installedComponents = prefs.reaInstalledComponents,
                            fingerprints = prefs.reaMcpFingerprints,
                        )
                    },
                )
            }
        }

        private const val KEY_OPEN = "mcp_dialog_open"
        private const val KEY_NAME = "mcp_dialog_name"
        private const val KEY_REMOTE = "mcp_dialog_remote"
        private const val KEY_URL = "mcp_dialog_url"
        private const val KEY_HEADERS = "mcp_dialog_headers"
        private const val KEY_COMMAND = "mcp_dialog_command"
        private const val KEY_ENV = "mcp_dialog_env"
        private const val KEY_IS_NEW = "mcp_dialog_is_new"
    }
}
