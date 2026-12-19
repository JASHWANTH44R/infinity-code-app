package com.infinitycode.included

import android.content.SharedPreferences
import com.infinitycode.BuildConfig
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class SupabaseSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
    val userId: String,
)

interface SupabaseSessionStore {
    fun load(): SupabaseSession?
    fun save(session: SupabaseSession)
    fun clear()
}

class SharedPreferencesSessionStore(private val prefs: SharedPreferences) : SupabaseSessionStore {
    override fun load(): SupabaseSession? {
        val access = prefs.getString(KEY_ACCESS, "").orEmpty()
        val refresh = prefs.getString(KEY_REFRESH, "").orEmpty()
        val expires = prefs.getLong(KEY_EXPIRES, 0L)
        val userId = prefs.getString(KEY_USER_ID, "").orEmpty()
        if (access.isBlank() || expires <= 0L) return null
        return SupabaseSession(access, refresh, expires, userId)
    }

    override fun save(session: SupabaseSession) {
        prefs.edit()
            .putString(KEY_ACCESS, session.accessToken)
            .putString(KEY_REFRESH, session.refreshToken)
            .putLong(KEY_EXPIRES, session.expiresAtMs)
            .putString(KEY_USER_ID, session.userId)
            .apply()
    }

    override fun clear() {
        prefs.edit()
            .remove(KEY_ACCESS)
            .remove(KEY_REFRESH)
            .remove(KEY_EXPIRES)
            .remove(KEY_USER_ID)
            .apply()
    }

    private companion object {
        const val KEY_ACCESS = "supabase_access_token"
        const val KEY_REFRESH = "supabase_refresh_token"
        const val KEY_EXPIRES = "supabase_expires_at_ms"
        const val KEY_USER_ID = "supabase_user_id"
    }
}

/**
 * Anonymous Supabase Auth session manager (no sign-in UI). The app creates an anonymous
 * Supabase user once and transparently refreshes the access token before it expires.
 */
class SupabaseAuthClient(
    private val baseUrl: String = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
    private val publishableKey: String = BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim(),
    private val store: SupabaseSessionStore,
    private val executor: HttpJsonExecutor = OkHttpJsonExecutor(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()

    @Volatile
    private var cached: SupabaseSession? = store.load()

    val isConfigured: Boolean get() = baseUrl.isNotBlank() && publishableKey.isNotBlank()

    fun cachedSession(): SupabaseSession? = cached

    fun needsRefresh(session: SupabaseSession, nowMs: Long = clock()): Boolean =
        session.expiresAtMs - nowMs <= REFRESH_MARGIN_MS

    suspend fun ensureSession(forceRefresh: Boolean = false): Result<SupabaseSession> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { ensureSessionLocked(forceRefresh) }
            }
        }

    private fun ensureSessionLocked(forceRefresh: Boolean): SupabaseSession {
        if (!isConfigured) {
            throw IOException("Supabase backend is not configured in this build.")
        }
        val existing = cached ?: store.load()?.also { cached = it }
        val now = clock()
        if (!forceRefresh && existing != null &&
            existing.accessToken.isNotBlank() && !needsRefresh(existing, now)
        ) {
            return existing
        }

        if (existing != null && existing.refreshToken.isNotBlank()) {
            val refreshed = runCatching { refreshSession(existing) }
            refreshed.getOrNull()?.let { session ->
                saveSession(session)
                return session
            }
            // If refresh failed because the network is briefly down, a still-valid token can
            // keep working until it actually expires.
            if (!forceRefresh && existing.accessToken.isNotBlank() && existing.expiresAtMs > now + 30_000L) {
                return existing
            }
        }

        val created = signUpAnonymously()
        saveSession(created)
        return created
    }

    private fun saveSession(session: SupabaseSession) {
        cached = session
        store.save(session)
    }

    private fun signUpAnonymously(): SupabaseSession {
        val result = executor.execute(
            method = "POST",
            url = "$baseUrl/auth/v1/signup",
            headers = baseHeaders(),
            body = JSONObject()
                .put("data", JSONObject())
                .put("gotrue_meta_security", JSONObject())
                .toString(),
        )
        if (result.status !in 200..299) {
            throw IOException("Could not create an anonymous session (HTTP ${result.status}).")
        }
        return parseSessionResponse(result.body, fallbackRefresh = "", fallbackUserId = "")
    }

    private fun refreshSession(existing: SupabaseSession): SupabaseSession {
        val result = executor.execute(
            method = "POST",
            url = "$baseUrl/auth/v1/token?grant_type=refresh_token",
            headers = baseHeaders(),
            body = JSONObject().put("refresh_token", existing.refreshToken).toString(),
        )
        if (result.status !in 200..299) {
            throw IOException("Could not refresh the session (HTTP ${result.status}).")
        }
        return parseSessionResponse(
            result.body,
            fallbackRefresh = existing.refreshToken,
            fallbackUserId = existing.userId,
        )
    }

    private fun baseHeaders(): Map<String, String> = mapOf(
        "apikey" to publishableKey,
        "Content-Type" to "application/json; charset=utf-8",
        "Accept" to "application/json",
    )

    private fun parseSessionResponse(
        raw: String,
        fallbackRefresh: String,
        fallbackUserId: String,
    ): SupabaseSession {
        val root = runCatching { JSONObject(raw) }.getOrElse {
            throw IOException("Supabase Auth returned an unreadable response.")
        }
        val sessionObj = root.optJSONObject("session")
        val source = sessionObj ?: root
        val accessToken = source.optString("access_token", "").trim()
        if (accessToken.isEmpty()) {
            val message = root.optString("error_description", "")
                .ifBlank { root.optString("msg", "") }
                .ifBlank { root.optString("error", "") }
            throw IOException(
                if (message.isNotBlank()) "Supabase Auth: $message"
                else "Supabase Auth did not return an access token."
            )
        }
        val refreshToken = source.optString("refresh_token", "").trim().ifBlank { fallbackRefresh }
        val expiresInSec = source.optLong("expires_in", 3600L).coerceAtLeast(60L)
        val expiresAt = source.optLong("expires_at", 0L)
        val expiresAtMs = if (expiresAt > 0L) expiresAt * 1000L else clock() + expiresInSec * 1000L
        val userObj = root.optJSONObject("user") ?: source.optJSONObject("user")
        val userId = userObj?.optString("id", "")?.trim().orEmpty().ifBlank { fallbackUserId }
        return SupabaseSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtMs = expiresAtMs,
            userId = userId,
        )
    }

    companion object {
        /** Refresh proactively when less than 5 minutes remain. */
        const val REFRESH_MARGIN_MS = 5 * 60 * 1000L
    }
}
