package com.infinitycode.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.engine.GitBranchInfo
import com.infinitycode.engine.GitCommitEntry
import com.infinitycode.engine.GitEngine
import com.infinitycode.engine.GitOperationOutcome
import com.infinitycode.engine.GitStatusSnapshot
import com.infinitycode.engine.GitUserIdentity
import com.infinitycode.engine.ProotGitCommandRunner
import com.infinitycode.engine.ProotRunner
import com.infinitycode.model.LinuxDistro
import com.infinitycode.security.KeystoreSecretStore
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.SecretStore
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GitUiState(
    val activeProject: ProjectEntity? = null,
    val status: GitStatusSnapshot = GitStatusSnapshot(isGitRepo = false),
    val branches: List<GitBranchInfo> = emptyList(),
    val commits: List<GitCommitEntry> = emptyList(),
    val identity: GitUserIdentity = GitUserIdentity(),
    val originUrl: String = "",
    val savedUsername: String = "",
    val hasSavedToken: Boolean = false,
    val maskedTokenHint: String = "",
    val isBusy: Boolean = false,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    val lastCommandOutput: String = "",
)

class GitViewModel(
    application: Application,
) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "infinity_git_secure_creds"
        private const val KEY_USERNAME = "git_username"
        private const val KEY_ENCRYPTED_TOKEN = "git_pat_encrypted"
        private const val KEY_TOKEN_HINT = "git_pat_hint"
    }

    private val prefsRepo = InstallPreferencesRepository(application)
    private val secretStore: SecretStore = KeystoreSecretStore()
    private val securePrefs by lazy { application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private var currentDistro: LinuxDistro = LinuxDistro.UBUNTU_24_04

    private val prootRunner = ProotRunner(application)
    private val gitEngine = GitEngine(
        runner = ProotGitCommandRunner(
            prootRunner = prootRunner,
            distroProvider = { currentDistro },
        )
    )

    private var onWorkspaceFilesChanged: (() -> Unit)? = null

    private val _uiState = MutableStateFlow(GitUiState())
    val uiState: StateFlow<GitUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val username = securePrefs.getString(KEY_USERNAME, "").orEmpty()
            val hasToken = securePrefs.getString(KEY_ENCRYPTED_TOKEN, "").orEmpty().isNotBlank()
            val hint = securePrefs.getString(KEY_TOKEN_HINT, "").orEmpty()
            _uiState.update {
                it.copy(
                    savedUsername = username,
                    hasSavedToken = hasToken,
                    maskedTokenHint = hint,
                )
            }
        }
        viewModelScope.launch {
            prefsRepo.stateFlow.collect { state ->
                currentDistro = state.selectedDistro
            }
        }
    }

    fun setWorkspaceMutationListener(listener: () -> Unit) {
        onWorkspaceFilesChanged = listener
    }

    fun bindProject(project: ProjectEntity?) {
        val changed = _uiState.value.activeProject?.id != project?.id
        _uiState.update { it.copy(activeProject = project) }
        if (changed && project != null) {
            refreshAll()
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    fun refreshAll() {
        val project = _uiState.value.activeProject ?: return
        val rootDir = File(project.hostRootPath)
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                val status = gitEngine.status(rootDir)
                val branches = if (status.isGitRepo) gitEngine.listBranches(rootDir) else emptyList()
                val commits = if (status.isGitRepo) gitEngine.logHistory(rootDir, 40) else emptyList()
                val identity = if (status.isGitRepo) gitEngine.getIdentity(rootDir) else GitUserIdentity()
                val origin = if (status.isGitRepo) gitEngine.getRemoteOriginUrl(rootDir) else ""
                _uiState.update {
                    it.copy(
                        status = status,
                        branches = branches,
                        commits = commits,
                        identity = identity,
                        originUrl = origin,
                        isBusy = false,
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = LogRedactor.redact(t.message ?: "Failed to inspect Git status."),
                    )
                }
            }
        }
    }

    fun saveCredentials(username: String, token: String) {
        val cleanUser = username.trim()
        val cleanToken = token.trim()
        try {
            val editor = securePrefs.edit().putString(KEY_USERNAME, cleanUser)
            if (cleanToken.isNotEmpty()) {
                val encrypted = secretStore.encrypt(cleanToken)
                editor.putString(KEY_ENCRYPTED_TOKEN, encrypted)
                editor.putString(KEY_TOKEN_HINT, secretStore.maskForDisplay(cleanToken))
            }
            editor.apply()
            _uiState.update {
                it.copy(
                    savedUsername = cleanUser,
                    hasSavedToken = securePrefs.getString(KEY_ENCRYPTED_TOKEN, "").orEmpty().isNotBlank(),
                    maskedTokenHint = securePrefs.getString(KEY_TOKEN_HINT, "").orEmpty(),
                    bannerMessage = "Saved Git credentials encrypted in Android Keystore.",
                    errorMessage = null,
                )
            }
        } catch (t: Throwable) {
            _uiState.update { it.copy(errorMessage = "Unable to encrypt Git token: ${t.message}") }
        }
    }

    fun clearCredentials() {
        securePrefs.edit().clear().apply()
        _uiState.update {
            it.copy(
                savedUsername = "",
                hasSavedToken = false,
                maskedTokenHint = "",
                bannerMessage = "Cleared saved Git credentials.",
                errorMessage = null,
            )
        }
    }

    fun decryptSavedToken(): String? {
        val encrypted = securePrefs.getString(KEY_ENCRYPTED_TOKEN, "").orEmpty()
        if (encrypted.isBlank()) return null
        return runCatching { secretStore.decrypt(encrypted) }.getOrNull()
    }

    fun initRepo() = runGitAction("Init") { root -> gitEngine.init(root) }

    fun cloneRepo(remoteUrl: String, subdir: String = ".") = runGitAction("Clone") { root ->
        gitEngine.cloneIntoProject(
            projectRoot = root,
            remoteUrl = remoteUrl,
            targetSubdir = subdir,
            authUsername = _uiState.value.savedUsername,
            authToken = decryptSavedToken(),
        )
    }

    fun stageFile(path: String) = runGitAction("Stage") { root -> gitEngine.stage(root, listOf(path)) }

    fun stageAll() = runGitAction("Stage all") { root -> gitEngine.stageAll(root) }

    fun unstageFile(path: String) = runGitAction("Unstage") { root -> gitEngine.unstage(root, listOf(path)) }

    fun commit(message: String) = runGitAction("Commit") { root -> gitEngine.commit(root, message) }

    fun createBranch(name: String, checkout: Boolean) = runGitAction("Create branch") { root ->
        gitEngine.createBranch(root, name, checkout)
    }

    fun switchBranch(name: String) = runGitAction("Switch branch") { root ->
        gitEngine.switchBranch(root, name)
    }

    fun renameBranch(oldName: String, newName: String) = runGitAction("Rename branch") { root ->
        gitEngine.renameBranch(root, oldName, newName)
    }

    fun deleteBranch(name: String, force: Boolean = false) = runGitAction("Delete branch") { root ->
        gitEngine.deleteBranch(root, name, force)
    }

    fun setIdentity(name: String, email: String) = runGitAction("Set identity") { root ->
        gitEngine.setIdentity(root, name, email)
    }

    fun setOriginUrl(url: String) = runGitAction("Set origin") { root ->
        gitEngine.setRemoteOriginUrl(root, url)
    }

    fun pull() = runGitAction("Pull") { root ->
        gitEngine.pull(
            projectRoot = root,
            authUsername = _uiState.value.savedUsername,
            authToken = decryptSavedToken(),
        )
    }

    fun push(forceWithLease: Boolean = false, confirmedForcePush: Boolean = false) = runGitAction("Push") { root ->
        gitEngine.push(
            projectRoot = root,
            authUsername = _uiState.value.savedUsername,
            authToken = decryptSavedToken(),
            forceWithLease = forceWithLease,
            confirmedForcePush = confirmedForcePush,
        )
    }

    fun hardReset(targetRef: String = "HEAD", confirmedHardReset: Boolean = false) = runGitAction("Hard reset") { root ->
        gitEngine.hardReset(
            projectRoot = root,
            targetRef = targetRef,
            confirmedHardReset = confirmedHardReset,
        )
    }

    private fun runGitAction(
        label: String,
        action: suspend (File) -> GitOperationOutcome,
    ) {
        val project = _uiState.value.activeProject
        if (project == null) {
            _uiState.update { it.copy(errorMessage = "Select a project first to use Git.") }
            return
        }
        val root = File(project.hostRootPath)
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, bannerMessage = null) }
            try {
                val outcome = action(root)
                EnvironmentCoordinator.appendLog(
                    tag = "GIT",
                    message = "[$label] ${outcome.message}",
                    isError = !outcome.success,
                )
                if (outcome.workspaceMutated) {
                    onWorkspaceFilesChanged?.invoke()
                }
                val status = gitEngine.status(root)
                val branches = if (status.isGitRepo) gitEngine.listBranches(root) else emptyList()
                val commits = if (status.isGitRepo) gitEngine.logHistory(root, 40) else emptyList()
                val identity = if (status.isGitRepo) gitEngine.getIdentity(root) else GitUserIdentity()
                val origin = if (status.isGitRepo) gitEngine.getRemoteOriginUrl(root) else ""
                _uiState.update {
                    it.copy(
                        status = status,
                        branches = branches,
                        commits = commits,
                        identity = identity,
                        originUrl = origin,
                        isBusy = false,
                        bannerMessage = if (outcome.success) outcome.message else null,
                        errorMessage = if (!outcome.success) outcome.message else null,
                        lastCommandOutput = outcome.rawOutput,
                    )
                }
            } catch (t: Throwable) {
                val safeMsg = LogRedactor.redact(t.message ?: "$label failed.", listOfNotNull(decryptSavedToken()))
                EnvironmentCoordinator.appendLog("GIT", "[$label] $safeMsg", isError = true)
                _uiState.update {
                    it.copy(isBusy = false, errorMessage = safeMsg)
                }
            }
        }
    }
}
