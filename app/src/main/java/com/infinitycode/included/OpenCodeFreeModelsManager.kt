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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/**
 * Owns the admin-controlled OpenCode free-model allowlist:
 * - reads openCodeModelAllowlist from Supabase (RLS, shared anonymous session),
 * - subscribes to Realtime Postgres Changes on the same table,
 * - caches the last-known allowlist for offline use,
 * - exposes StateFlow consumed by the chat model catalog filter.
 *
 * This is a separate, key-free visibility layer; it does not touch the paid proxy catalog.
 */
object OpenCodeFreeModelsManager {
    private const val PREFS_NAME = "opencode_free_models_v1"
    private const val KEY_CACHE = "allowlist_cache_json"
    private const val RECONNECT_MIN_MS = 1_000L
    private const val RECONNECT_MAX_MS = 30_000L
    private const val TABLE = "openCodeModelAllowlist"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()

    private val _state = MutableStateFlow(OpenCodeFreeModelsState())
    val state: StateFlow<OpenCodeFreeModelsState> = _state.asStateFlow()

    @Volatile private var initialized = false
    private lateinit var prefs: SharedPreferences
    private lateinit var api: SupabaseOpenCodeFreeAllowlistApi
    private var realtime: SupabaseRealtimeClient? = null
    private var realtimeToken: String? = null
    @Volatile private var realtimeConnected = false
    private var reconnectJob: Job? = null
    private var reconnectDelayMs = RECONNECT_MIN_MS

    fun init(context: Context) {
        if (initialized) return
        // Keep Robolectric/unit tests hermetic (no live network).
        if (Build.FINGERPRINT.contains("robolectric", ignoreCase = true)) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            api = SupabaseOpenCodeFreeAllowlistApi(
                baseUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
                publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
            )
            val cached = OpenCodeFreeModels.fromCacheJson(prefs.getString(KEY_CACHE, null))
            _state.value = _state.value.copy(entries = cached)
            initialized = true
            if (!IncludedModels.isConfigured()) {
                _state.value = _state.value.copy(
                    availability = OpenCodeFreeModelsAvailability.UNAVAILABLE,
                    errorMessage = "OpenCode free-model allowlist is unavailable (Supabase backend not configured in this build).",
                )
                return
            }
            startRealtimeClient()
            scope.launch { refreshInternal() }
            scope.launch {
                IncludedModelsManager.session
                    .map { it?.accessToken }
                    .distinctUntilChanged()
                    .collect { token ->
                        if (!token.isNullOrBlank()) {
                            realtimeToken = token
                            realtime?.updateAccessToken(token)
                            refreshInternal()
                        }
                    }
            }
        }
    }

    fun isInitialized(): Boolean = initialized

    fun requestRefresh() {
        if (!initialized || !IncludedModels.isConfigured()) return
        scope.launch { refreshInternal() }
    }

    suspend fun refreshNow() {
        if (!initialized || !IncludedModels.isConfigured()) return
        refreshInternal()
    }

    private suspend fun refreshInternal() {
        if (!initialized || !IncludedModels.isConfigured()) return
        refreshMutex.withLock {
            _state.value = _state.value.copy(
                availability = if (_state.value.entries.isEmpty()) {
                    OpenCodeFreeModelsAvailability.LOADING
                } else {
                    _state.value.availability
                },
                errorMessage = null,
            )
            val token = IncludedModelsManager.ensureFreshAccessToken()
            if (token.isNullOrBlank()) {
                _state.value = _state.value.copy(
                    availability = OpenCodeFreeModelsAvailability.UNAVAILABLE,
                    errorMessage = "Could not authenticate with the models backend.",
                )
                scheduleReconnect()
                return
            }
            val entriesResult = runCatching { api.fetchAllowlist(token) }
            val entries = entriesResult.getOrNull()
            if (entries == null) {
                val error = entriesResult.exceptionOrNull()
                _state.value = _state.value.copy(
                    availability = OpenCodeFreeModelsAvailability.UNAVAILABLE,
                    errorMessage = error?.message ?: "OpenCode free-model allowlist is unreachable.",
                )
                scheduleReconnect()
                return
            }
            prefs.edit().putString(KEY_CACHE, OpenCodeFreeModels.toCacheJson(entries)).apply()
            _state.value = _state.value.copy(
                entries = entries,
                availability = OpenCodeFreeModelsAvailability.AVAILABLE,
                lastSyncedAtMs = System.currentTimeMillis(),
                errorMessage = null,
            )
            reconnectDelayMs = RECONNECT_MIN_MS
            ensureRealtime(token)
        }
    }

    private fun startRealtimeClient() {
        val base = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
        val key = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
        if (base.isBlank() || key.isBlank()) return
        realtime = SupabaseRealtimeClient(
            socketUrl = RealtimeProtocol.socketUrl(base, key),
            onEvent = ::onRealtimeEvent,
            okHttpClient = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build(),
            table = TABLE,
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
                    availability = OpenCodeFreeModelsAvailability.AVAILABLE,
                    errorMessage = null,
                )
            }
            is RealtimeEvent.PostgresChange -> {
                if (event.table != TABLE) return
                val current = _state.value.entries
                val record = if (event.type.equals("DELETE", ignoreCase = true)) {
                    null
                } else {
                    OpenCodeFreeModels.parseEntry(event.recordJson)
                }
                val oldId = event.oldId ?: event.oldJson?.optString("modelId", "")?.trim()
                    ?.takeIf { it.isNotEmpty() }
                val updated = OpenCodeFreeModels.applyRealtimeEvent(
                    current = current,
                    type = event.type,
                    record = record,
                    oldId = oldId,
                )
                if (updated != current) {
                    prefs.edit().putString(KEY_CACHE, OpenCodeFreeModels.toCacheJson(updated)).apply()
                    _state.value = _state.value.copy(
                        entries = updated,
                        availability = OpenCodeFreeModelsAvailability.AVAILABLE,
                        lastSyncedAtMs = System.currentTimeMillis(),
                        errorMessage = null,
                    )
                }
            }
            is RealtimeEvent.JoinError -> {
                realtimeConnected = false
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
        if (!initialized || !IncludedModels.isConfigured()) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            delay(reconnectDelayMs)
            refreshInternal()
            reconnectJob = null
            if (_state.value.availability != OpenCodeFreeModelsAvailability.AVAILABLE) {
                reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                scheduleReconnect()
            }
        }
    }
}
