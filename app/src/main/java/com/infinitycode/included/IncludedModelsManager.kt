package com.infinitycode.included

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.infinitycode.BuildConfig
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/**
 * Owns the hidden admin-provided models catalog:
 * - anonymous Supabase session + transparent token refresh,
 * - RLS-scoped REST fetch of adminModels,
 * - Supabase Realtime (Postgres Changes) subscription with cached last-known list and
 *   automatic reconnect/reconcile,
 * - a StateFlow the chat ViewModel merges into the model picker and syncs to OpenCode.
 */
object IncludedModelsManager {
    private const val PREFS_NAME = "included_models_v1"
    private const val KEY_MODELS_CACHE = "models_cache_json"
    private const val TOKEN_REFRESH_TICK_MS = 30_000L
    private const val RECONNECT_MIN_MS = 1_000L
    private const val RECONNECT_MAX_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()

    private val _state = MutableStateFlow(IncludedModelsState())
    val state: StateFlow<IncludedModelsState> = _state.asStateFlow()

    private val _session = MutableStateFlow<SupabaseSession?>(null)
    val session: StateFlow<SupabaseSession?> = _session.asStateFlow()

    @Volatile private var initialized = false
    private lateinit var prefs: SharedPreferences
    private lateinit var authClient: SupabaseAuthClient
    private lateinit var api: SupabaseIncludedModelsApi
    private var realtime: SupabaseRealtimeClient? = null
    private var realtimeToken: String? = null
    private var realtimeConnected = false
    private var reconnectJob: Job? = null
    private var reconnectDelayMs = RECONNECT_MIN_MS
    private var tokenLoopJob: Job? = null

    fun init(context: Context) {
        if (initialized) return
        // Unit/Robolectric tests must stay hermetic: never sign in or hit the live backend.
        if (Build.FINGERPRINT.contains("robolectric", ignoreCase = true)) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            authClient = SupabaseAuthClient(
                baseUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
                publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
                store = SharedPreferencesSessionStore(prefs),
            )
            api = SupabaseIncludedModelsApi(
                baseUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
                publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
            )
            val cached = IncludedModels.fromCacheJson(prefs.getString(KEY_MODELS_CACHE, null))
            _session.value = authClient.cachedSession()
            _state.value = _state.value.copy(
                models = cached,
                availability = if (authClient.isConfigured && cached.isNotEmpty()) {
                    IncludedModelsAvailability.IDLE
                } else {
                    IncludedModelsAvailability.IDLE
                },
                sessionReady = _session.value != null,
            )
            initialized = true
            if (!authClient.isConfigured) {
                _state.value = _state.value.copy(
                    availability = IncludedModelsAvailability.UNAVAILABLE,
                    errorMessage = "Included models are unavailable (Supabase backend not configured in this build).",
                )
                return
            }
            startRealtimeClient()
            startTokenRefreshLoop()
            scope.launch { refreshInternal() }
        }
    }

    fun isInitialized(): Boolean = initialized

    /** Snapshot used by OpenCode config generation (empty when not initialized/configured). */
    fun currentEnabledModels(): List<IncludedModel> = _state.value.enabledModels

    /** Explicit admin-chosen default model id, only if that model is enabled. */
    fun currentDefaultModelId(): String? =
        _state.value.models.firstOrNull { it.enabled && it.isDefault }?.id

    fun requestRefresh() {
        if (!initialized || !authClient.isConfigured) return
        scope.launch { refreshInternal() }
    }

    suspend fun refreshNow(forceTokenRefresh: Boolean = false) {
        if (!initialized || !authClient.isConfigured) return
        refreshInternal(forceTokenRefresh)
    }

    /** Ensures the session is fresh before a chat request; returns the current access token. */
    suspend fun ensureFreshAccessToken(): String? {
        if (!initialized || !authClient.isConfigured) return null
        return authClient.ensureSession(forceRefresh = false).getOrNull()?.also { session ->
            if (session != _session.value) {
                publishSession(session)
                realtime?.updateAccessToken(session.accessToken)
                realtimeToken = session.accessToken
            }
        }?.accessToken
    }

    private suspend fun refreshInternal(forceTokenRefresh: Boolean = false, connectRealtime: Boolean = true) {
        if (!initialized || !authClient.isConfigured) return
        refreshMutex.withLock {
            _state.value = _state.value.copy(
                availability = if (_state.value.models.isEmpty()) IncludedModelsAvailability.LOADING else _state.value.availability,
                errorMessage = null,
            )
            val sessionResult = authClient.ensureSession(forceRefresh = forceTokenRefresh)
            val session = sessionResult.getOrElse { error ->
                _state.value = _state.value.copy(
                    availability = IncludedModelsAvailability.UNAVAILABLE,
                    errorMessage = error.message ?: "Could not authenticate with the models backend.",
                    sessionReady = false,
                )
                scheduleReconnect()
                return
            }
            if (session != _session.value) {
                publishSession(session)
            }

            val modelsResult = runCatching { api.fetchAdminModels(session) }
            var models = modelsResult.getOrNull()
            if (models == null && modelsResult.exceptionOrNull() is UnauthorizedException) {
                // Token may have been revoked/rotated server-side: force refresh and retry once.
                val retrySession = authClient.ensureSession(forceRefresh = true).getOrNull()
                if (retrySession != null) {
                    publishSession(retrySession)
                    models = runCatching { api.fetchAdminModels(retrySession) }.getOrNull()
                }
            }
            if (models == null) {
                val error = modelsResult.exceptionOrNull()
                _state.value = _state.value.copy(
                    availability = IncludedModelsAvailability.UNAVAILABLE,
                    errorMessage = error?.message ?: "Models backend is unreachable.",
                    sessionReady = true,
                )
                scheduleReconnect()
                return
            }

            prefs.edit().putString(KEY_MODELS_CACHE, IncludedModels.toCacheJson(models)).apply()
            _state.value = _state.value.copy(
                models = models,
                availability = IncludedModelsAvailability.AVAILABLE,
                lastSyncedAtMs = System.currentTimeMillis(),
                errorMessage = null,
                sessionReady = true,
            )
            reconnectDelayMs = RECONNECT_MIN_MS
            if (connectRealtime) ensureRealtime(session.accessToken)
        }
    }

    private fun publishSession(session: SupabaseSession) {
        _session.value = session
        _state.value = _state.value.copy(sessionReady = true)
    }

    private fun startRealtimeClient() {
        val base = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
        val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
        if (base.isBlank() || key.isBlank()) return
        val url = RealtimeProtocol.socketUrl(base, key)
        realtime = SupabaseRealtimeClient(
            socketUrl = url,
            onEvent = ::onRealtimeEvent,
            okHttpClient = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build(),
        )
    }

    private fun ensureRealtime(accessToken: String) {
        val client = realtime ?: return
        if (realtimeConnected && realtimeToken == accessToken) return
        realtimeToken = accessToken
        realtimeConnected = false
        client.connect(accessToken)
    }

    private fun onRealtimeEvent(event: RealtimeEvent) {
        when (event) {
            RealtimeEvent.Joined -> {
                realtimeConnected = true
                reconnectDelayMs = RECONNECT_MIN_MS
                _state.value = _state.value.copy(
                    availability = IncludedModelsAvailability.AVAILABLE,
                    errorMessage = null,
                    sessionReady = true,
                )
            }
            is RealtimeEvent.PostgresChange -> {
                val current = _state.value.models
                val updated = IncludedModels.applyRealtimeEvent(
                    current = current,
                    type = event.type,
                    record = event.record,
                    oldId = event.oldId,
                )
                if (updated != current) {
                    prefs.edit().putString(KEY_MODELS_CACHE, IncludedModels.toCacheJson(updated)).apply()
                    _state.value = _state.value.copy(
                        models = updated,
                        availability = IncludedModelsAvailability.AVAILABLE,
                        lastSyncedAtMs = System.currentTimeMillis(),
                        errorMessage = null,
                    )
                }
            }
            is RealtimeEvent.JoinError -> {
                realtimeConnected = false
                // RLS/expired token or subscription error: reconcile + resubscribe with backoff.
                scheduleReconnect()
            }
            is RealtimeEvent.Disconnected -> {
                realtimeConnected = false
                scheduleReconnect()
            }
            RealtimeEvent.Other -> Unit
        }
    }

    private fun scheduleReconnect() {
        if (!initialized || !authClient.isConfigured) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            delay(reconnectDelayMs)
            // Reconcile over REST first (picks up changes missed while offline), then rejoin.
            refreshInternal(forceTokenRefresh = false, connectRealtime = true)
            reconnectJob = null
            if (_state.value.availability != IncludedModelsAvailability.AVAILABLE) {
                reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                scheduleReconnect()
            }
        }
    }

    private fun startTokenRefreshLoop() {
        tokenLoopJob?.cancel()
        tokenLoopJob = scope.launch {
            while (isActive) {
                delay(TOKEN_REFRESH_TICK_MS)
                val current = _session.value ?: continue
                if (authClient.needsRefresh(current)) {
                    val result = authClient.ensureSession(forceRefresh = true)
                    result.onSuccess { refreshed ->
                        if (refreshed.accessToken != current.accessToken) {
                            publishSession(refreshed)
                            realtime?.updateAccessToken(refreshed.accessToken)
                            realtimeToken = refreshed.accessToken
                            // Reconcile catalog with the fresh token (also keeps availability accurate).
                            val models = runCatching { api.fetchAdminModels(refreshed) }.getOrNull()
                            if (models != null) {
                                prefs.edit().putString(KEY_MODELS_CACHE, IncludedModels.toCacheJson(models)).apply()
                                _state.value = _state.value.copy(
                                    models = models,
                                    availability = IncludedModelsAvailability.AVAILABLE,
                                    lastSyncedAtMs = System.currentTimeMillis(),
                                    errorMessage = null,
                                    sessionReady = true,
                                )
                            }
                        }
                    }.onFailure { error ->
                        _state.value = _state.value.copy(
                            availability = IncludedModelsAvailability.UNAVAILABLE,
                            errorMessage = error.message ?: "Session refresh failed.",
                            sessionReady = false,
                        )
                        scheduleReconnect()
                    }
                }
            }
        }
    }
}
