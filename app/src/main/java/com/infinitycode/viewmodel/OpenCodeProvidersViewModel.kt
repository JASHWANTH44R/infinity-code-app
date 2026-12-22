package com.infinitycode.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.R
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.service.EnvironmentCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OpenCodeProvidersUiState(
    val loading: Boolean = true,
    val integrations: List<AuthIntegration> = emptyList(),
    val integrationSupported: Boolean = true,
    val credentials: List<AuthCredential> = emptyList(),
    val hiddenProviders: Set<String> = emptySet(),
    val hiddenModels: Set<String> = emptySet(),
    val signIn: SignInState = SignInState.Idle,
    val signInLabel: String = "",
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    /** OpenCode is not running yet (or unreachable): show a calm notice, not a red error. */
    val serverUnavailable: Boolean = false,
)

/**
 * State for the OpenCode provider page. Sign-in talks to OpenCode's own integration API, which is
 * guarded: a 404/405 marks integrations unsupported and the UI falls back to API keys.
 */
class OpenCodeProvidersViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = InstallPreferencesRepository(application)
    private val client = OpenCodeClient()

    private fun text(resId: Int, vararg args: Any): String =
        getApplication<Application>().getString(resId, *args)

    private val _uiState = MutableStateFlow(OpenCodeProvidersUiState())
    val uiState: StateFlow<OpenCodeProvidersUiState> = _uiState.asStateFlow()

    private var pollJob: kotlinx.coroutines.Job? = null
    /** Bumped whenever a sign-in starts or is cancelled, so stale server answers are ignored. */
    private var signInGeneration = 0

    init {
        viewModelScope.launch {
            prefsRepo.stateFlow.collect { prefs ->
                _uiState.update {
                    it.copy(hiddenProviders = prefs.hiddenProviderIds, hiddenModels = prefs.hiddenModelIds)
                }
            }
        }
        refresh()
        // OpenCode may still be starting when this page opens: load providers as soon as it is up.
        viewModelScope.launch {
            var wasAlive = false
            EnvironmentCoordinator.sessionState.collect { session ->
                val alive = session.runtimeHealth.isServerAlive
                if (alive && !wasAlive) refresh()
                wasAlive = alive
            }
        }
    }

    private fun port(): Int = EnvironmentCoordinator.sessionState.value.runtimeHealth.port

    private suspend fun password(): String =
        runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")

    private fun nameOf(integrationId: String): String =
        _uiState.value.integrations.firstOrNull { it.id == integrationId }?.name ?: integrationId

    /** HTTP errors keep their status; real connectivity failures read as such. */
    private fun errorMessageOf(error: Throwable): String {
        val raw = error.message.orEmpty()
        val code = Regex("^HTTP (\\d{3})").find(raw)?.groupValues?.get(1)?.toIntOrNull()
        val detail = if (code != null) raw.removePrefix("HTTP $code").removePrefix(":").trim().ifBlank { null } else raw
        return OpenCodeProvidersLogic.safeErrorMessage(code, detail)
    }

    private fun isConnectivityFailure(error: Throwable): Boolean =
        error is java.io.IOException &&
            error !is OpenCodeClient.UnsupportedIntegrationApiException &&
            !error.message.orEmpty().startsWith("HTTP ")

    private fun methodOf(integrationId: String, methodId: String): AuthMethod? =
        _uiState.value.integrations
            .firstOrNull { it.id == integrationId }
            ?.methods
            ?.firstOrNull { it.id == methodId }

    /** Turns the form's raw text answers into the typed JSON object OpenCode expects. */
    private fun typedAnswers(
        integrationId: String,
        methodId: String,
        answers: Map<String, String>,
    ): Map<String, Any> {
        if (answers.isEmpty()) return emptyMap()
        val method = methodOf(integrationId, methodId) ?: return emptyMap()
        return OpenCodeProviderPortLogic.answerValues(method.fields, answers)
    }

    fun refresh() {
        viewModelScope.launch {
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!health.isServerAlive) {
                // OpenCode is still starting: do not spam a connection error at the user.
                _uiState.update {
                    it.copy(loading = false, serverUnavailable = true, errorMessage = null)
                }
                return@launch
            }
            _uiState.update { it.copy(loading = true, errorMessage = null, serverUnavailable = false) }
            val p = port()
            val pw = password()
            val integrations = withContext(Dispatchers.IO) { client.listIntegrations(port = p, password = pw) }
            val credentials = withContext(Dispatchers.IO) { client.listCredentials(port = p, password = pw) }
            integrations.fold(
                onSuccess = { list ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            integrations = list,
                            integrationSupported = true,
                            credentials = credentials.getOrDefault(emptyList()),
                            serverUnavailable = false,
                        )
                    }
                },
                onFailure = { error ->
                    val unsupported = error is OpenCodeClient.UnsupportedIntegrationApiException
                    val connectivity = isConnectivityFailure(error)
                    _uiState.update {
                        it.copy(
                            loading = false,
                            integrationSupported = !unsupported,
                            credentials = credentials.getOrDefault(it.credentials),
                            serverUnavailable = connectivity,
                            errorMessage = if (unsupported || connectivity) null else errorMessageOf(error),
                        )
                    }
                },
            )
        }
    }

    fun signInWithKey(
        integrationId: String,
        methodId: String,
        key: String,
        answers: Map<String, String> = emptyMap(),
    ) {
        if (key.isBlank()) {
            _uiState.update { it.copy(errorMessage = text(R.string.opencode_providers_enter_key)) }
            return
        }
        _uiState.update {
            it.copy(signIn = OpenCodeProvidersLogic.start(), errorMessage = null, signInLabel = integrationId)
        }
        viewModelScope.launch {
            val typed = typedAnswers(integrationId, methodId, answers)
            val result = withContext(Dispatchers.IO) {
                client.connectIntegrationWithKey(
                    integrationId = integrationId,
                    key = key.trim(),
                    answers = typed,
                    port = port(),
                    password = password(),
                )
            }
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            signIn = OpenCodeProvidersLogic.onSuccess(nameOf(integrationId)),
                            bannerMessage = text(R.string.opencode_providers_connected_banner, nameOf(integrationId)),
                        )
                    }
                    refresh()
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(signIn = OpenCodeProvidersLogic.onFailure(errorMessageOf(e)))
                    }
                },
            )
        }
    }

    fun signInExternal(
        integrationId: String,
        methodId: String,
        answers: Map<String, String> = emptyMap(),
    ) {
        _uiState.update {
            it.copy(signIn = OpenCodeProvidersLogic.start(), errorMessage = null, signInLabel = integrationId)
        }
        viewModelScope.launch {
            val typed = typedAnswers(integrationId, methodId, answers)
            val result = withContext(Dispatchers.IO) {
                client.connectIntegrationExternal(
                    integrationId = integrationId,
                    methodId = methodId,
                    answers = typed,
                    port = port(),
                    password = password(),
                )
            }
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            signIn = OpenCodeProvidersLogic.onSuccess(nameOf(integrationId)),
                            bannerMessage = text(R.string.opencode_providers_connected_banner, nameOf(integrationId)),
                        )
                    }
                    refresh()
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(signIn = OpenCodeProvidersLogic.onFailure(errorMessageOf(e)))
                    }
                },
            )
        }
    }

    fun cancelSignIn() {
        signInGeneration++
        val attempt = (_uiState.value.signIn as? SignInState.WaitingForCode)?.attemptId
            ?: (_uiState.value.signIn as? SignInState.WaitingForBrowser)?.attemptId
        val integrationId = _uiState.value.signInLabel
        pollJob?.cancel()
        _uiState.update { it.copy(signIn = SignInState.Idle) }
        if (attempt != null && integrationId.isNotBlank()) {
            viewModelScope.launch {
                withContext(Dispatchers.IO) { client.cancelOAuth(integrationId, attempt, port = port(), password = password()) }
            }
        }
    }

    /** Starts an OAuth sign-in for [methodId] and polls until it completes, fails or times out. */
    fun signInOAuth(
        integrationId: String,
        methodId: String,
        answers: Map<String, String> = emptyMap(),
    ) {
        val generation = ++signInGeneration
        _uiState.update {
            it.copy(signIn = OpenCodeProvidersLogic.start(), errorMessage = null, signInLabel = integrationId)
        }
        viewModelScope.launch {
            val typed = typedAnswers(integrationId, methodId, answers)
            val result = withContext(Dispatchers.IO) {
                client.startOAuth(
                    integrationId = integrationId,
                    methodId = methodId,
                    answers = typed,
                    port = port(),
                    password = password(),
                )
            }
            result.fold(
                onSuccess = { attempt ->
                    // The sheet was dismissed (or another method chosen) while the attempt started:
                    // stop this sign-in on the server instead of polling for a cancelled one.
                    if (generation != signInGeneration) {
                        if (attempt.attemptId.isNotBlank()) {
                            withContext(Dispatchers.IO) {
                                client.cancelOAuth(integrationId, attempt.attemptId, port = port(), password = password())
                            }
                        }
                        return@fold
                    }
                    if (attempt.attemptId.isBlank()) {
                        _uiState.update {
                            it.copy(signIn = OpenCodeProvidersLogic.onFailure(text(R.string.opencode_providers_did_not_start)))
                        }
                        return@fold
                    }
                    val code = OpenCodeProvidersLogic.userCode(attempt.instructions, attempt.url).orEmpty()
                    val expiresIn = attempt.expiresAtMs
                        ?.let { ((it - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L) }
                        ?: 300L
                    val expiresAtMs = attempt.expiresAtMs
                        ?: (System.currentTimeMillis() + expiresIn * 1000L)
                    _uiState.update {
                        it.copy(
                            signIn = OpenCodeProvidersLogic.waitingForCode(
                                code = code,
                                attemptId = attempt.attemptId,
                                expiresInSeconds = expiresIn,
                                url = attempt.url,
                                instructions = attempt.instructions,
                                paste = attempt.paste,
                                mode = attempt.mode,
                                returnsToLoopback = OpenCodeProvidersLogic.returnsToLoopback(attempt.url),
                                expiresAtMs = expiresAtMs,
                            ),
                        )
                    }
                    // Cancelled after the check above but before the waiting state was set.
                    if (generation != signInGeneration) {
                        withContext(Dispatchers.IO) {
                            client.cancelOAuth(integrationId, attempt.attemptId, port = port(), password = password())
                        }
                        return@fold
                    }
                    pollOAuth(integrationId, attempt.attemptId, generation)
                },
                onFailure = { e ->
                    if (generation == signInGeneration) {
                        _uiState.update {
                            it.copy(signIn = OpenCodeProvidersLogic.onFailure(errorMessageOf(e)))
                        }
                    }
                },
            )
        }
    }

    /** Pastes the code for a device-code attempt; the poll picks up completion. */
    fun submitOAuthCode(code: String) {
        val clean = code.trim()
        if (clean.isBlank()) return
        val attemptId = (_uiState.value.signIn as? SignInState.WaitingForCode)?.attemptId
            ?: (_uiState.value.signIn as? SignInState.WaitingForBrowser)?.attemptId
            ?: return
        val integrationId = _uiState.value.signInLabel
        val generation = signInGeneration
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                client.completeOAuth(integrationId, attemptId, clean, port = port(), password = password())
            }
            if (generation != signInGeneration) return@launch
            result.onFailure { e ->
                _uiState.update { it.copy(signIn = OpenCodeProvidersLogic.onFailure(errorMessageOf(e))) }
            }
        }
    }

    private fun pollOAuth(integrationId: String, attemptId: String, generation: Int) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            val deadline = System.currentTimeMillis() + 5 * 60_000L
            while (System.currentTimeMillis() < deadline) {
                delay(2_500L)
                if (generation != signInGeneration) return@launch
                val status = withContext(Dispatchers.IO) {
                    client.oauthStatus(integrationId, attemptId, port = port(), password = password())
                }
                if (generation != signInGeneration) return@launch
                when (val resolved = status.getOrNull()) {
                    is OpenCodeClient.OpenCodeOAuthStatus.Complete -> {
                        _uiState.update {
                            it.copy(
                                signIn = OpenCodeProvidersLogic.onSuccess(nameOf(integrationId)),
                                bannerMessage = text(R.string.opencode_providers_connected_banner, nameOf(integrationId)),
                            )
                        }
                        refresh()
                        return@launch
                    }
                    is OpenCodeClient.OpenCodeOAuthStatus.Failed -> {
                        _uiState.update { it.copy(signIn = OpenCodeProvidersLogic.onFailure(resolved.message)) }
                        return@launch
                    }
                    else -> Unit
                }
            }
            if (generation == signInGeneration) {
                _uiState.update { it.copy(signIn = OpenCodeProvidersLogic.onTimeout()) }
            }
        }
    }

    fun activateCredential(credentialId: String) {
        val label = _uiState.value.credentials.firstOrNull { it.id == credentialId }?.label
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { client.activateCredential(credentialId, port = port(), password = password()) }
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(bannerMessage = label?.let { name -> text(R.string.opencode_providers_now_using, name) } ?: text(R.string.opencode_providers_account_switched))
                    }
                    refresh()
                },
                onFailure = { e ->
                    _uiState.update { it.copy(errorMessage = errorMessageOf(e)) }
                },
            )
        }
    }

    fun disconnectCredential(credentialId: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { client.removeCredential(credentialId, port = port(), password = password()) }
            result.fold(
                onSuccess = { _uiState.update { it.copy(bannerMessage = text(R.string.opencode_providers_disconnected)) }; refresh() },
                onFailure = { e -> _uiState.update { it.copy(errorMessage = errorMessageOf(e)) } },
            )
        }
    }

    fun toggleProvider(id: String) {
        viewModelScope.launch {
            val next = OpenCodeProvidersLogic.toggle(_uiState.value.hiddenProviders, id)
            prefsRepo.setHiddenProviderIds(next)
        }
    }

    fun toggleModel(id: String) {
        viewModelScope.launch {
            val next = OpenCodeProvidersLogic.toggle(_uiState.value.hiddenModels, id)
            prefsRepo.setHiddenModelIds(next)
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(bannerMessage = null, errorMessage = null) }
    }
}
