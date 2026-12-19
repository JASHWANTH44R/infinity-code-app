package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.SkillInfo
import com.infinitycode.engine.SkillRepository
import com.infinitycode.service.EnvironmentCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OpenCodeSkillsUiState(
    val loading: Boolean = true,
    val skills: List<SkillInfo> = emptyList(),
    val sourceInput: String = "",
    val discovering: Boolean = false,
    val discovered: List<FoundSkill> = emptyList(),
    val selectedFolders: Set<String> = emptySet(),
    val busySkillId: String? = null,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
) {
    val skillCount: Int get() = skills.size
}

class OpenCodeSkillsViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = SkillRepository(application)
    private val prefsRepo = InstallPreferencesRepository(application)
    private val _uiState = MutableStateFlow(OpenCodeSkillsUiState())
    val uiState: StateFlow<OpenCodeSkillsUiState> = _uiState.asStateFlow()

    private var lastSource: GitHubSource? = null

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val skills = withContext(Dispatchers.IO) { repository.listSkills() }
            _uiState.update { it.copy(loading = false, skills = skills) }
        }
    }

    /** Reloads a running OpenCode server so skill enable/disable policies take effect right away. */
    private suspend fun reloadRunningOpenCodeConfig() {
        withContext(Dispatchers.IO) {
            runCatching {
                val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                if (health.isServerAlive) {
                    val password = prefsRepo.ensureServerPassword()
                    OpenCodeClient().reloadConfig(port = health.port, password = password)
                }
            }
        }
    }

    fun onSourceChange(value: String) {
        _uiState.update { it.copy(sourceInput = value, errorMessage = null) }
    }

    fun findSkills() {
        val source = OpenCodeSkillsLogic.parseSource(_uiState.value.sourceInput)
        if (source == null) {
            _uiState.update { it.copy(errorMessage = "Enter owner/repo or a github.com link.") }
            return
        }
        lastSource = source
        _uiState.update { it.copy(discovering = true, discovered = emptyList(), selectedFolders = emptySet(), errorMessage = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.discover(source) }
            result.fold(
                onSuccess = { discovery ->
                    _uiState.update {
                        it.copy(
                            discovering = false,
                            discovered = discovery.skills,
                            selectedFolders = discovery.skills.map { s -> s.folder }.toSet(),
                            bannerMessage = "${discovery.skills.size} skill(s) found. Pick the ones to add.",
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            discovering = false,
                            errorMessage = error.message ?: "Could not reach GitHub.",
                        )
                    }
                },
            )
        }
    }

    fun toggleFolder(folder: String) {
        _uiState.update {
            val next = it.selectedFolders.toMutableSet()
            if (!next.add(folder)) next.remove(folder)
            it.copy(selectedFolders = next)
        }
    }

    fun addSelected() {
        val source = lastSource ?: return
        val state = _uiState.value
        if (state.selectedFolders.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Pick at least one skill.") }
            return
        }
        _uiState.update { it.copy(discovering = true, errorMessage = null) }
        viewModelScope.launch {
            val discovery = withContext(Dispatchers.IO) { repository.discover(source) }.getOrNull()
            if (discovery == null) {
                _uiState.update { it.copy(discovering = false, errorMessage = "Could not read the repository again.") }
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                repository.addSkills(source, discovery, state.selectedFolders.toList())
            }
            result.fold(
                onSuccess = { added ->
                    reloadRunningOpenCodeConfig()
                    _uiState.update {
                        it.copy(
                            discovering = false,
                            discovered = emptyList(),
                            selectedFolders = emptySet(),
                            bannerMessage = "Added ${added.size} skill(s). Start a new chat to load them.",
                        )
                    }
                    refresh()
                },
                onFailure = { error ->
                    _uiState.update { it.copy(discovering = false, errorMessage = error.message ?: "Could not add the skills.") }
                },
            )
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        _uiState.update { it.copy(busySkillId = id, errorMessage = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.setEnabled(id, enabled) }
            result.fold(
                onSuccess = {
                    reloadRunningOpenCodeConfig()
                    _uiState.update {
                        it.copy(
                            busySkillId = null,
                            bannerMessage = if (enabled) "'$id' turned on" else "'$id' turned off",
                        )
                    }
                    refresh()
                },
                onFailure = { error ->
                    _uiState.update { it.copy(busySkillId = null, errorMessage = error.message ?: "Could not change the skill.") }
                    refresh()
                },
            )
        }
    }

    fun update(id: String) {
        _uiState.update { it.copy(busySkillId = id, errorMessage = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.resync(id) }
            result.fold(
                onSuccess = {
                    reloadRunningOpenCodeConfig()
                    _uiState.update { it.copy(busySkillId = null, bannerMessage = "'$id' updated") }
                    refresh()
                },
                onFailure = { error ->
                    _uiState.update { it.copy(busySkillId = null, errorMessage = error.message ?: "Could not update the skill.") }
                },
            )
        }
    }

    fun remove(id: String) {
        _uiState.update { it.copy(busySkillId = id, errorMessage = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.removeSkill(id) }
            result.fold(
                onSuccess = {
                    reloadRunningOpenCodeConfig()
                    _uiState.update { it.copy(busySkillId = null, bannerMessage = "'$id' removed") }
                    refresh()
                },
                onFailure = { error ->
                    _uiState.update { it.copy(busySkillId = null, errorMessage = error.message ?: "Could not remove the skill.") }
                },
            )
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }
}